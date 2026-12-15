package org.example.service.impl;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.dto.order.*;
import org.example.entity.OrderInvoice;
import org.example.exp.AppBadException;
import org.example.mapper.SaleTermsMapper;
import org.example.utils.SalePricing;
import org.example.exp.AppNotFoundException;
import org.example.exp.AppConflictException;
import org.example.repository.OrderInvoiceRepository;
import org.example.repository.OrderPaymentRepository;
import org.example.utils.OrderPaymentTotals;
import org.springframework.security.access.AccessDeniedException;

import feign.FeignException;
import lombok.extern.slf4j.Slf4j;
import org.example.client.CompanyClient;
import org.example.client.ControlClient;
import org.example.client.ProductClient;
import org.example.client.SaleCustomerClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.example.entity.Order;
import org.example.entity.OrderItem;
import org.example.enums.OrderStatus;
import org.example.enums.AppLanguage;
import org.example.enums.Currency;
import org.example.service.ResourceBundleService;
import org.example.client.SellerWorkflowClient;
import org.example.exp.AppServiceUnavailableException;

import java.time.LocalDate;
import java.util.*;

import org.example.exp.OrderException;
import org.example.mapper.OrderMapper;
import org.example.repository.OrderRepository;
import org.example.repository.OrderSpecification;
import org.example.service.OrderService;
import org.example.utils.OrderRequestUtils;
import org.example.utils.SpringSecurityUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.function.Supplier;

@Service
@Slf4j
public class OrderServiceImpl implements OrderService {

    private static final int RECOVERY_BATCH_SIZE = 100;
    private static final Duration MAX_RESERVATION_DURATION = Duration.ofDays(30);

    private final OrderRepository orderRepository;
    private final OrderInvoiceRepository orderInvoiceRepository;
    private final ProductClient productClient;
    private final CompanyClient companyClient;
    private final ControlClient controlClient;
    private final Clock clock;
    private final Duration reservationDuration;
    private final TransactionTemplate transactionTemplate;
    private final OrderMapper orderMapper;
    private final ResourceBundleService messageService;
    private final SellerWorkflowClient leads;
    private final ObjectMapper objectMapper;
    private final SaleCustomerClient customers;
    private final OrderPaymentRepository payments;

    public OrderServiceImpl(
            OrderRepository orderRepository, OrderInvoiceRepository orderInvoiceRepository,
            ProductClient productClient,
            CompanyClient companyClient,
            ControlClient controlClient,
            Clock clock,
            PlatformTransactionManager transactionManager,
            OrderMapper orderMapper,
            ResourceBundleService messageService,
            SellerWorkflowClient leads,
            @Value("${order.reservation-ttl}") Duration reservationDuration, ObjectMapper objectMapper,
            SaleCustomerClient customers, OrderPaymentRepository payments
    ) {
        this.orderInvoiceRepository = orderInvoiceRepository;
        this.objectMapper = objectMapper;
        this.customers = customers;
        this.payments = payments;
        validateReservationDuration(reservationDuration);

        this.orderRepository = orderRepository;
        this.productClient = productClient;
        this.companyClient = companyClient;
        this.controlClient = controlClient;
        this.clock = clock;
        this.orderMapper = orderMapper;
        this.messageService = messageService;
        this.leads = leads;
        this.reservationDuration = reservationDuration;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Override
    public OrderResponse create(OrderCreateRequest request, AppLanguage language) {
        Long buyerId = SpringSecurityUtil.getProfileId();
        validateDeliveryCoordinates(request.longitude(), request.latitude(), language);
        String idempotencyKey = request.idempotencyKey().strip();
        String requestHash = OrderRequestUtils.createRequestHash(request);

        Long orderId = findOrCreateOrder(request, buyerId, idempotencyKey, requestHash, language);

        // Lokal buyurtma oldin saqlanadi. Control javobi yo'qolsa, shu ID bilan qayta uriniladi.
        OrderResponse response = resume(orderId, language);

        if (response.status() == OrderStatus.REJECTED) {
            throw new AppConflictException(response.failureReason());
        }

        return response;
    }

    private void validateDeliveryCoordinates(BigDecimal longitude, BigDecimal latitude, AppLanguage language) {
        if (longitude == null || latitude == null) {
            throw new AppBadException(messageService.getMessage("order.coordinates.required", language));
        }
        if (!OrderRequestUtils.areCoordinatesValid(longitude, latitude)) {
            throw new AppBadException(messageService.getMessage("order.coordinates.invalid", language));
        }
    }

    @Override
    public Page<OrderResponse> getBuyerOrders(OrderFilter filter, AppLanguage language) {
        Long buyerId = SpringSecurityUtil.getProfileId();
        Specification<Order> specification = OrderSpecification.forBuyer(buyerId, filter);

        return findOrders(specification, filter, language);
    }

    @Override
    public Page<OrderResponse> getSellerOrders(OrderFilter filter, AppLanguage language) {
        Long sellerId = SpringSecurityUtil.getProfileId();

        if (filter.getCompanyId() == null) {
            throw new AppBadException(messageService.getMessage("order.company.required", language));
        }

        requireActiveCompanyOwner(filter.getCompanyId(), sellerId, language);
        Specification<Order> specification = OrderSpecification.forSeller(filter);

        return findOrders(specification, filter, language);
    }

    @Override
    public OrderResponse get(Long orderId, AppLanguage language) {
        checkOrderAccess(orderId, false, language);
        return resume(orderId, language);
    }

    @Override
    public OrderResponse ship(Long orderId, AppLanguage language) {
        checkOrderAccess(orderId, true, language);
        resume(orderId, language);
        markOrderAsShipping(orderId, language);

        OrderResponse response = resume(orderId, language);

        if (response.status() != OrderStatus.SHIPPED) {
            throw new AppConflictException(messageService.getMessage("order.reservation.expired", language));
        }

        return response;
    }

    @Override
    public OrderResponse cancel(Long orderId, AppLanguage language) {
        checkOrderAccess(orderId, false, language);
        resume(orderId, language);
        markOrderAsCancelling(orderId, language);

        return resume(orderId, language);
    }

    @Override
    public OrderResponse resume(Long orderId, AppLanguage language) {
        // Bir buyurtmani jo'natish va bekor qilish qulf sabab bir vaqtda bajarilmaydi.
        return transactionTemplate.execute(transactionStatus -> synchronizeWithControl(orderId, language));
    }

    @Override
    public void recover(AppLanguage language) {
        List<OrderStatus> pendingStatuses = List.of(
                OrderStatus.RESERVING,
                OrderStatus.RESERVED,
                OrderStatus.SHIPPING,
                OrderStatus.CANCELLING
        );

        Pageable batch = PageRequest.of(0, RECOVERY_BATCH_SIZE);
        List<Long> orderIds = orderRepository.pending(pendingStatuses, batch);

        for (Long orderId : orderIds) {
            try {
                resume(orderId, language);
            } catch (RuntimeException exception) {
                String diagnostic = exception instanceof OrderException orderException
                        ? orderException.getDiagnostic() : exception.getClass().getSimpleName();
                log.warn("Buyurtma sinxronlash kechiktirildi, orderId={}, diagnostic={}", orderId, diagnostic);
                postponeRecovery(orderId, language);
            }
        }
    }

    @Override
    public OrderCostumerDebitResponse orderCustomerDebit(Long companyId, AppLanguage language) {
        Long profileId = SpringSecurityUtil.getProfileId();
        requireActiveCompanyOwner(companyId, profileId, language);
        List<OrderInvoice> issuedInvoices = orderInvoiceRepository.findIssuedByCompanyId(companyId);
        Map<Long, Costumers> debtsByCustomer = new LinkedHashMap<>();
        Map<Long, BigDecimal> additionalPayments = additionalPayments(companyId);

        for (OrderInvoice issuedInvoice : issuedInvoices) {
            InvoiceResponse invoice = OrderPaymentTotals.apply(readInvoice(issuedInvoice.getPayload()),
                    additionalPayments.getOrDefault(issuedInvoice.getOrderId(), BigDecimal.ZERO));

            if (invoice.paymentMethod() != SaleRequest.PaymentMethod.CREDIT
                    || invoice.remainingAmount().signum() <= 0
                    || invoice.customerId() == null) {
                continue;
            }

            Currency currency = Currency.valueOf(invoice.currency());

            Costumers debt = debtsByCustomer.computeIfAbsent(invoice.customerId(), customerId -> {
                Costumers customer = new Costumers();
                customer.setCustomerId(customerId);
                customer.setAmountByCurrency(new EnumMap<>(Currency.class));
                customer.setUnpaidInvoiceCount(0L);
                return customer;
            });

            debt.getAmountByCurrency().merge(currency, invoice.remainingAmount(), BigDecimal::add);
            debt.setUnpaidInvoiceCount(debt.getUnpaidInvoiceCount() + 1);

            LocalDate dueDate = invoice.paymentDueDate();
            LocalDate nearest = debt.getNearestDueDate();
            if (dueDate != null && (nearest == null || dueDate.isBefore(nearest))) {
                debt.setNearestDueDate(dueDate);
            }
        }

        return new OrderCostumerDebitResponse(companyId, new ArrayList<>(debtsByCustomer.values()));
    }

    @Override
    public CustomerAccountResponse customerAccount(Long companyId, Long customerId, AppLanguage language) {
        requireActiveCompanyOwner(companyId, SpringSecurityUtil.getProfileId(), language);
        Map<String, BigDecimal> sold = new TreeMap<>();
        Map<String, BigDecimal> paid = new TreeMap<>();
        Map<String, BigDecimal> remaining = new TreeMap<>();
        List<CustomerAccountResponse.Sale> sales = new ArrayList<>();
        LocalDate nearestDueDate = null;
        Map<Long, BigDecimal> additionalPayments = additionalPayments(companyId);

        for (OrderInvoice saved : orderInvoiceRepository.findIssuedByCompanyId(companyId)) {
            InvoiceResponse invoice = OrderPaymentTotals.apply(readInvoice(saved.getPayload()),
                    additionalPayments.getOrDefault(saved.getOrderId(), BigDecimal.ZERO));
            if (!customerId.equals(invoice.customerId())) {
                continue;
            }
            if (invoice.paymentMethod() == SaleRequest.PaymentMethod.CREDIT) {
                sold.merge(invoice.currency(), invoice.totalAmount(), BigDecimal::add);
                paid.merge(invoice.currency(), invoice.paidAmount(), BigDecimal::add);
                remaining.merge(invoice.currency(), invoice.remainingAmount(), BigDecimal::add);
                LocalDate due = invoice.paymentDueDate();
                if (invoice.remainingAmount().signum() > 0 && due != null
                        && (nearestDueDate == null || due.isBefore(nearestDueDate))) {
                    nearestDueDate = due;
                }
            }
            List<CustomerAccountResponse.Product> products = invoice.items().stream()
                    .map(item -> new CustomerAccountResponse.Product(
                            item.productId(), item.productName(), item.quantity()))
                    .toList();
            sales.add(new CustomerAccountResponse.Sale(
                    invoice.orderId(), invoice.orderNumber(), invoice.number(), invoice.currency(),
                    invoice.issuedAt(), invoice.totalAmount(), invoice.paidAmount(), invoice.remainingAmount(),
                    invoice.paymentDueDate(), invoice.paymentStatus(), invoice.attachmentIds(), products));
        }
        for (Order order : orderRepository.findByCompanyIdAndCustomerIdAndStatusIn(companyId, customerId,
                List.of(OrderStatus.RESERVING, OrderStatus.RESERVED, OrderStatus.FINALIZING))) {
            List<CustomerAccountResponse.Product> products = order.getItems().stream()
                    .map(item -> new CustomerAccountResponse.Product(
                            item.getProductId(), item.getProductName(), item.getQuantity()))
                    .toList();
            sales.add(new CustomerAccountResponse.Sale(order.getId(),
                    OrderRequestUtils.orderNumber(order.getId(), order.getLeadId()), null, order.getCurrency(),
                    order.getCreatedAt(), order.getTotalAmount(), null, null, null, "PENDING_SALE", List.of(), products));
        }
        sales.sort(Comparator.comparing(CustomerAccountResponse.Sale::issuedAt).reversed()
                .thenComparing(CustomerAccountResponse.Sale::orderId, Comparator.reverseOrder()));
        return new CustomerAccountResponse(companyId, customerId, sold, paid, remaining, nearestDueDate, sales);
    }

    private Map<Long, BigDecimal> additionalPayments(Long companyId) {
        Map<Long, BigDecimal> totals = new HashMap<>();
        for (OrderPaymentRepository.PaymentTotal payment : payments.totalsByCompany(companyId)) {
            totals.put(payment.getOrderId(), payment.getAmount());
        }
        return totals;
    }

    private InvoiceResponse readInvoice(String payload) {
        try {
            return objectMapper.readValue(payload, InvoiceResponse.class);
        } catch (JsonProcessingException exception) {
            throw new AppServiceUnavailableException(
                    "order.dependency.unavailable",
                    "operation=customer-debts failure=invalid_invoice_payload"
            );
        }
    }

    private Long findOrCreateOrder(
            OrderCreateRequest request,
            Long buyerId,
            String idempotencyKey,
            String requestHash,
            AppLanguage language
    ) {
        Optional<Order> existingOrder = orderRepository.findByBuyerIdAndIdempotencyKey(buyerId, idempotencyKey);

        if (existingOrder.isPresent()) {
            validateSameRequest(existingOrder.get(), requestHash, language);
            return existingOrder.get().getId();
        }

        Order newOrder = prepareOrder(request, buyerId, idempotencyKey, requestHash, language);

        try {
            return transactionTemplate.execute(transactionStatus -> orderRepository.saveAndFlush(newOrder).getId());
        } catch (DataIntegrityViolationException exception) {
            // Ikki bir xil so'rov parallel kelsa, birinchi saqlangan buyurtmadan foydalanamiz.
            Order savedOrder = orderRepository.findByBuyerIdAndIdempotencyKey(buyerId, idempotencyKey)
                    .orElseThrow(() -> exception);

            validateSameRequest(savedOrder, requestHash, language);
            return savedOrder.getId();
        }
    }

    private Order prepareOrder(
            OrderCreateRequest request,
            Long buyerId,
            String idempotencyKey,
            String requestHash,
            AppLanguage language
    ) {
        if (idempotencyKey.isEmpty()) {
            throw new AppBadException(messageService.getMessage("order.idempotency.required", language));
        }

        Instant createdAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Order order = new Order();

        order.setBuyerId(buyerId);
        order.setCompanyId(request.companyId());
        order.setPaymentMethod(request.paymentMethod());
        order.setCustomerId(request.customerId());
        order.setBuyerName(OrderRequestUtils.normalizeText(request.buyerName()));
        order.setBuyerPhone(OrderRequestUtils.normalizeText(request.buyerPhone()));
        order.setDeliveryMethod(request.deliveryMethod());
        validateCustomerSelection(order, language);
        order.setIdempotencyKey(idempotencyKey);
        order.setRequestHash(requestHash);
        order.setStatus(OrderStatus.RESERVING);
        order.setDeliveryAddress(OrderRequestUtils.normalizeText(request.deliveryAddress()));
        order.setLongitude(request.longitude());
        order.setLatitude(request.latitude());
        order.setNote(OrderRequestUtils.normalizeText(request.note()));
        order.setCreatedAt(createdAt);
        order.setUpdatedAt(createdAt);
        order.setExpiresAt(createdAt.plus(reservationDuration));

        addOrderItems(order, request.items(), language);
        return order;
    }

    // Mijoz sotuvchining ro'yxatidan tanlanadi; boshqa kompaniya mijozini ulab bo'lmaydi.
    private void validateCustomerSelection(Order order, AppLanguage language) {
        boolean credit = order.getPaymentMethod() == SaleRequest.PaymentMethod.CREDIT;
        if (order.getCustomerId() == null) {
            if (credit) {
                throw new AppConflictException(messageService.getMessage("sale.contract.required", language));
            }
            return;
        }
        if (!SpringSecurityUtil.isSeller()) {
            throw new AccessDeniedException(messageService.getMessage("sale.customer.mismatch", language));
        }
        requireActiveCompanyOwner(order.getCompanyId(), order.getBuyerId(), language);
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwt)) {
            throw new AccessDeniedException("order.profile.required");
        }
        var result = callRemoteService("customer.details",
                () -> customers.get(order.getCustomerId(), "Bearer " + jwt.getToken().getTokenValue()), language);
        if (result == null || !Boolean.TRUE.equals(result.success()) || result.data() == null
                || !order.getCustomerId().equals(result.data().id())
                || !order.getCompanyId().equals(result.data().companyId())) {
            throw new AccessDeniedException(messageService.getMessage("sale.customer.mismatch", language));
        }
        var customer = result.data();
        if (credit && OrderRequestUtils.normalizeText(customer.contractNumber()) == null) {
            throw new AppConflictException(messageService.getMessage("sale.contract.required", language));
        }
        if (order.getBuyerName() == null) order.setBuyerName(customer.name());
        if (order.getBuyerPhone() == null) order.setBuyerPhone(customer.phone());
    }

    private void addOrderItems(Order order, List<OrderCreateRequest.Item> requestedItems, AppLanguage language) {
        List<OrderCreateRequest.Item> sortedItems = new ArrayList<>(requestedItems);
        sortedItems.sort(Comparator.comparing(OrderCreateRequest.Item::productId));

        Set<Long> addedProductIds = new HashSet<>();
        BigDecimal totalAmount = BigDecimal.ZERO;
        Long companySellerId = null;

        for (OrderCreateRequest.Item requestedItem : sortedItems) {
            if (!addedProductIds.add(requestedItem.productId())) {
                throw new AppBadException(messageService.getMessage("order.product.duplicate", language));
            }

            ProductClient.ProductSnapshot product = callRemoteService(
                    "product.order-summary",
                    () -> productClient.get(requestedItem.productId()),
                    language
            );

            validateProduct(requestedItem, product, order.getCompanyId(), language);
            validateSameSellerAndCurrency(order, companySellerId, product, language);

            companySellerId = product.sellerId();
            order.setCurrency(product.currency());

            OrderItem orderItem = createOrderItem(order, requestedItem, product);
            order.getItems().add(orderItem);
            totalAmount = totalAmount.add(orderItem.getLineAmount());
        }

        requireActiveCompanyOwner(order.getCompanyId(), companySellerId, language);
        order.setTotalAmount(totalAmount);
    }

    private void validateProduct(
            OrderCreateRequest.Item requestedItem,
            ProductClient.ProductSnapshot product,
            Long companyId,
            AppLanguage language
    ) {
        if (product == null || !requestedItem.productId().equals(product.id())
                || product.companyId() == null || product.sellerId() == null
                || product.name() == null || product.name().isBlank()) {
            throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language), "operation=product.order-summary failure=invalid_response");
        }

        if (!companyId.equals(product.companyId())) {
            throw new AppBadException(messageService.getMessage("order.company.mixed", language));
        }

        if (!product.orderable() || product.price() == null
                || product.price().signum() <= 0 || product.currency() == null) {
            throw new AppConflictException(messageService.getMessage("order.product.unavailable", language));
        }

        BigDecimal price = product.price();
        boolean tooManyDecimalPlaces = price.stripTrailingZeros().scale() > 3;
        boolean tooManyIntegerDigits = price.precision() - price.scale() > 16;

        if (tooManyDecimalPlaces || tooManyIntegerDigits) {
            throw new AppConflictException(messageService.getMessage("order.price.precision", language));
        }

        if (product.minimumQuantity() != null) {
            BigDecimal minimumQuantity = BigDecimal.valueOf(product.minimumQuantity());

            if (requestedItem.quantity().compareTo(minimumQuantity) < 0) {
                throw new AppBadException(messageService.getMessage("order.quantity.minimum", language)
                                .formatted(product.minimumQuantity()),
                        "operation=product.quantity-check productId=" + product.id()
                                + " quantity=" + requestedItem.quantity() + " minimum=" + minimumQuantity);
            }
        }
    }

    private void validateSameSellerAndCurrency(
            Order order,
            Long companySellerId,
            ProductClient.ProductSnapshot product,
            AppLanguage language
    ) {
        if (order.getCurrency() != null && !order.getCurrency().equals(product.currency())) {
            throw new AppBadException(messageService.getMessage("order.currency.mixed", language));
        }

        if (companySellerId != null && !companySellerId.equals(product.sellerId())) {
            throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language), "operation=product.order-summary failure=seller_mismatch");
        }
    }

    private OrderItem createOrderItem(
            Order order,
            OrderCreateRequest.Item requestedItem,
            ProductClient.ProductSnapshot product
    ) {
        // Narx va nom frontenddan olinmaydi; buyurtmada Product-service bergan nusxa saqlanadi.
        OrderItem orderItem = new OrderItem();
        orderItem.setOrder(order);
        orderItem.setProductId(product.id());
        orderItem.setProductName(product.name());
        orderItem.setQuantity(requestedItem.quantity());
        orderItem.setUnitPrice(product.price());
        orderItem.setLineAmount(product.price().multiply(requestedItem.quantity()));

        return orderItem;
    }

    private Page<OrderResponse> findOrders(Specification<Order> specification, OrderFilter filter, AppLanguage language) {
        Sort sort = Sort.by(Sort.Direction.DESC, "createdAt", "id");
        Pageable pageable = PageRequest.of(filter.getPage() - 1, filter.getPerPage(), sort);

        return transactionTemplate.execute(transactionStatus -> {
            Page<Order> orders = orderRepository.findAll(specification, pageable);
            return orders.map(order -> orderMapper.toResponse(order, language));
        });
    }

    private void checkOrderAccess(Long orderId, boolean sellerOnly, AppLanguage language) {
        Long profileId = SpringSecurityUtil.getProfileId();

        transactionTemplate.executeWithoutResult(transactionStatus -> {
            Order order = findOrder(orderId, language);
            boolean isOrderBuyer = profileId.equals(order.getBuyerId());

            if (!sellerOnly && isOrderBuyer) {
                return;
            }

            if (!SpringSecurityUtil.isSeller()) {
                throw new AccessDeniedException(messageService.getMessage("order.order.not.owned", language));
            }

            requireActiveCompanyOwner(order.getCompanyId(), profileId, language);
        });
    }

    private void markOrderAsShipping(Long orderId, AppLanguage language) {
        // Niyat alohida tranzaksiyada saqlanadi. Control ishlamasa, fon vazifasi shu joydan davom etadi.
        transactionTemplate.executeWithoutResult(transactionStatus -> {
            Order order = findOrderForUpdate(orderId, language);

            if (order.getStatus() == OrderStatus.SHIPPED || order.getStatus() == OrderStatus.SHIPPING) {
                return;
            }

            if (order.getStatus() != OrderStatus.RESERVED) {
                throw new AppConflictException(messageService.getMessage("order.order.ship.invalid", language));
            }

            order.setStatus(OrderStatus.SHIPPING);
            order.setUpdatedAt(clock.instant());
        });
    }

    private void markOrderAsCancelling(Long orderId, AppLanguage language) {
        transactionTemplate.executeWithoutResult(transactionStatus -> {
            Order order = findOrderForUpdate(orderId, language);
            OrderStatus currentStatus = order.getStatus();

            if (currentStatus == OrderStatus.CANCELLING || currentStatus == OrderStatus.CANCELLED
                    || currentStatus == OrderStatus.EXPIRED || currentStatus == OrderStatus.REJECTED) {
                return;
            }

            if (currentStatus != OrderStatus.RESERVED) {
                throw new AppConflictException(messageService.getMessage("order.order.cancel.invalid", language));
            }

            order.setStatus(OrderStatus.CANCELLING);
            order.setUpdatedAt(clock.instant());
        });
    }

    private OrderResponse synchronizeWithControl(Long orderId, AppLanguage language) {
        Order order = findOrderForUpdate(orderId, language);
        if (order.getStatus() == OrderStatus.FINALIZING) return orderMapper.toResponse(order, language);

        if (isFinalStatus(order.getStatus())) {
            return orderMapper.toResponse(order, language);
        }

        ControlClient.Envelope controlResponse;

        try {
            controlResponse = sendControlRequest(order, language);
        } catch (FeignException exception) {
            if (isReservationRejected(order, exception)) {
                markReservationRejected(order);
                return orderMapper.toResponse(order, language);
            }

            // Tarmoq xatosida yakuniy holatni taxmin qilmaymiz; saqlangan niyat keyin qayta tekshiriladi.
            throw dependencyUnavailable("control.reservation." + order.getStatus(), exception, language);
        }

        validateControlResponse(order, controlResponse, language);
        applyReservationStatus(order, controlResponse.data(), language);

        return orderMapper.toResponse(order, language);
    }

    private ControlClient.Envelope sendControlRequest(Order order, AppLanguage language) {
        Long orderId = order.getId();
        Long companyId = order.getCompanyId();

        return switch (order.getStatus()) {
            case RESERVING -> controlClient.reserve(orderId, createReservationRequest(order), language.name());
            case SHIPPING -> controlClient.commit(orderId, companyId, language.name());
            case CANCELLING -> controlClient.release(orderId, companyId, language.name());
            case RESERVED -> controlClient.get(orderId, companyId, language.name());
            default -> throw new IllegalStateException("Kutilmagan order holati");
        };
    }

    private ControlClient.ReserveRequest createReservationRequest(Order order) {
        List<ControlClient.Item> reservationItems = new ArrayList<>();

        for (OrderItem orderItem : order.getItems()) {
            ControlClient.Item reservationItem = new ControlClient.Item(
                    orderItem.getProductId(),
                    orderItem.getQuantity()
            );
            reservationItems.add(reservationItem);
        }

        return new ControlClient.ReserveRequest(
                order.getCompanyId(),
                order.getBuyerId(),
                order.getExpiresAt(),
                reservationItems
        );
    }

    private void validateControlResponse(Order order, ControlClient.Envelope response, AppLanguage language) {
        if (response == null || !response.success() || response.data() == null) {
            throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language), "operation=control.reservation failure=invalid_response");
        }

        ControlClient.Reservation reservation = response.data();

        if (reservation.id() == null || reservation.id() <= 0
                || !order.getCompanyId().equals(reservation.companyId())
                || !order.getId().equals(reservation.orderId())) {
            throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language), "operation=control.reservation failure=identity_mismatch");
        }
    }

    private void applyReservationStatus(Order order, ControlClient.Reservation reservation, AppLanguage language) {
        OrderStatus newStatus = toOrderStatus(reservation.status(), language);
        boolean isFinishingOrder = order.getStatus() == OrderStatus.SHIPPING
                || order.getStatus() == OrderStatus.CANCELLING;

        if (isFinishingOrder && newStatus == OrderStatus.RESERVED) {
            throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language), "operation=control.reservation failure=unfinished_transition");
        }

        order.setReservationId(reservation.id());
        order.setStatus(newStatus);
        order.setUpdatedAt(clock.instant());

        if (newStatus == OrderStatus.SHIPPED && order.getShippedAt() == null) {
            order.setShippedAt(clock.instant());
        }

        if (newStatus == OrderStatus.CANCELLED && order.getCancelledAt() == null) {
            order.setCancelledAt(clock.instant());
        }
    }

    private OrderStatus toOrderStatus(String reservationStatus, AppLanguage language) {
        return switch (String.valueOf(reservationStatus)) {
            case "ACTIVE" -> OrderStatus.RESERVED;
            case "COMMITTED" -> OrderStatus.SHIPPED;
            case "RELEASED" -> OrderStatus.CANCELLED;
            case "EXPIRED" -> OrderStatus.EXPIRED;
            default -> throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language), "operation=control.reservation failure=unknown_status");
        };
    }

    private boolean isReservationRejected(Order order, FeignException exception) {
        int status = exception.status();
        boolean isBusinessError = status == 400 || status == 404 || status == 409;

        return order.getStatus() == OrderStatus.RESERVING && isBusinessError;
    }

    private void markReservationRejected(Order order) {
        boolean isExpired = !order.getExpiresAt().isAfter(clock.instant());

        order.setStatus(isExpired ? OrderStatus.EXPIRED : OrderStatus.REJECTED);
        order.setFailureReason("order.stock.unavailable");
        order.setUpdatedAt(clock.instant());
    }

    private boolean isFinalStatus(OrderStatus status) {
        return status == OrderStatus.SHIPPED || status == OrderStatus.CANCELLED
                || status == OrderStatus.EXPIRED || status == OrderStatus.REJECTED;
    }

    private void postponeRecovery(Long orderId, AppLanguage language) {
        transactionTemplate.executeWithoutResult(transactionStatus -> {
            Order order = findOrderForUpdate(orderId, language);
            order.setUpdatedAt(clock.instant());
        });
    }

    private Order findOrder(Long orderId, AppLanguage language) {
        return orderRepository.findById(orderId)
                .orElseThrow(() -> new AppNotFoundException(messageService.getMessage("order.order.not.found", language)));
    }

    private Order findOrderForUpdate(Long orderId, AppLanguage language) {
        return orderRepository.lock(orderId)
                .orElseThrow(() -> new AppNotFoundException(messageService.getMessage("order.order.not.found", language)));
    }

    private void requireActiveCompanyOwner(Long companyId, Long profileId, AppLanguage language) {
        CompanyClient.Ownership ownership = callRemoteService(
                "company.ownership-check",
                () -> companyClient.ownership(companyId, profileId),
                language
        );

        if (ownership == null || !companyId.equals(ownership.companyId())) {
            throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language), "operation=company.ownership-check failure=invalid_response");
        }

        if (!ownership.exists()) {
            throw new AppNotFoundException(messageService.getMessage("order.company.not.found", language));
        }

        if (!ownership.owner() || !ownership.active()) {
            throw new AccessDeniedException(messageService.getMessage("order.company.owner.required", language));
        }
    }

    private <T> T callRemoteService(String operation, Supplier<T> remoteCall, AppLanguage language) {
        try {
            return remoteCall.get();
        } catch (FeignException exception) {
            if (exception.status() == 404) {
                throw new AppNotFoundException(messageService.getMessage("order.resource.not.found", language));
            }

            throw dependencyUnavailable(operation, exception, language);
        }
    }

    private OrderException dependencyUnavailable(String operation, FeignException exception, AppLanguage language) {
        // -1 odatda HTTP javobi kelmagan tarmoq xatosini bildiradi.
        return new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language), "operation=" + operation
                + " upstream_status=" + exception.status()
                + " failure=" + exception.getClass().getSimpleName());
    }

    private void validateSameRequest(Order order, String requestHash, AppLanguage language) {
        if (!requestHash.equals(order.getRequestHash())) {
            throw new AppConflictException(messageService.getMessage("order.idempotency.conflict", language));
        }
    }

    private void validateReservationDuration(Duration duration) {
        if (duration.isNegative() || duration.isZero() || duration.compareTo(MAX_RESERVATION_DURATION) > 0) {
            throw new IllegalArgumentException("order.reservation-ttl 0 dan katta va 30 kundan oshmasin");
        }
    }


    @Override
    public OrderResponse acceptLead(Long leadId, LeadAcceptRequest request,
            String authorization, AppLanguage language) {
        SellerWorkflowClient.Lead lead = loadLeadForAcceptance(leadId, authorization, language);
        validateLeadItems(lead, request, language);
        String termsPayload = SaleTermsMapper.write(request.saleTerms(), objectMapper);
        OrderCreateRequest createRequest = createLeadOrderRequest(lead, request, language);
        Long orderId = findOrCreateLeadOrder(lead, createRequest, termsPayload, language);
        OrderResponse response = resume(orderId, language);
        if (!Set.of(OrderStatus.RESERVED, OrderStatus.FINALIZING, OrderStatus.SHIPPED).contains(response.status())) {
            throw new AppConflictException(messageService.getMessage("sale.lead.unreserved", language));
        }
        return response;
    }

    private SellerWorkflowClient.Lead loadLeadForAcceptance(
            Long leadId, String authorization, AppLanguage language) {
        SellerWorkflowClient.LeadEnvelope envelope = callRemoteService(
                "lead.details", () -> leads.lead(leadId, authorization), language);
        if (envelope == null || !Boolean.TRUE.equals(envelope.success()) || envelope.data() == null
                || !leadId.equals(envelope.data().id()) || envelope.data().buyerId() == null
                || envelope.data().companyId() == null) {
            throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language),
                    "operation=lead.details failure=invalid_response");
        }
        SellerWorkflowClient.Lead lead = envelope.data();
        Long sellerId = SpringSecurityUtil.getProfileId();
        if (!sellerId.equals(lead.sellerId())) {
            throw new AccessDeniedException(messageService.getMessage("order.access.denied", language));
        }
        requireActiveCompanyOwner(lead.companyId(), sellerId, language);
        return lead;
    }

    // Eski so'rovda lead manzili, yangi so'rovda kelishilgan yetkazish shartlari olinadi.
    private OrderCreateRequest createLeadOrderRequest(
            SellerWorkflowClient.Lead lead, LeadAcceptRequest request, AppLanguage language) {
        String address = lead.deliveryAddress();
        BigDecimal longitude = null;
        BigDecimal latitude = null;
        if (request.saleTerms() != null) {
            new SaleRequestValidator(messageService).validate(
                    SaleTermsMapper.reservationRequest(request.saleTerms()), language);
            address = request.saleTerms().deliveryAddress();
            longitude = request.saleTerms().longitude();
            latitude = request.saleTerms().latitude();
        }
        return new OrderCreateRequest(lead.companyId(), "lead:" + lead.id(),
                address, longitude, latitude, lead.comment(), request.items());
    }

    private void validateLeadItems(SellerWorkflowClient.Lead lead, LeadAcceptRequest request, AppLanguage language) {
        if (lead.items() == null || lead.items().isEmpty()) {
            throw new AppConflictException(messageService.getMessage("sale.lead.invalid", language));
        }
        Map<Long, BigDecimal> requestedQuantities = new TreeMap<>();
        for (SellerWorkflowClient.Item item : lead.items()) {
            if (item.productId() == null || item.quantity() == null || item.quantity().signum() <= 0
                    || requestedQuantities.putIfAbsent(item.productId(), item.quantity()) != null) {
                throw new AppConflictException(messageService.getMessage("sale.lead.invalid", language));
            }
        }
        Set<Long> acceptedProductIds = new HashSet<>();
        for (OrderCreateRequest.Item item : request.items()) {
            if (!acceptedProductIds.add(item.productId())) {
                throw new AppConflictException(messageService.getMessage("order.product.duplicate", language));
            }
            BigDecimal requestedQuantity = requestedQuantities.get(item.productId());
            if (requestedQuantity == null || item.quantity().compareTo(requestedQuantity) > 0) {
                throw new AppConflictException(messageService.getMessage("sale.quantity.invalid", language));
            }
            if (item.quantity().compareTo(requestedQuantity) < 0 && !request.buyerAgreementConfirmed()) {
                throw new AppConflictException(messageService.getMessage("sale.agreement.required", language));
            }
        }
        if (!acceptedProductIds.equals(requestedQuantities.keySet())) {
            throw new AppConflictException(messageService.getMessage("sale.quantity.invalid", language));
        }
    }

    private Long findOrCreateLeadOrder(SellerWorkflowClient.Lead lead, OrderCreateRequest request, String termsPayload, AppLanguage language) {
        Long leadId = lead.id();
        String hash = OrderRequestUtils.createRequestHash(request, termsPayload);
        Optional<Order> existing = orderRepository.findByLeadId(leadId);
        if (existing.isPresent()) {
            validateSameRequest(existing.get(), hash, language);
            return existing.get().getId();
        }
        if (!Set.of("NEW", "VIEWED", "CONTACTED").contains(lead.status())) {
            throw new AppConflictException(messageService.getMessage("sale.lead.invalid", language));
        }
        Order order = prepareOrder(request, lead.buyerId(), request.idempotencyKey(), hash, language);
        order.setLeadId(leadId);
        order.setSaleTerms(termsPayload);
        if (termsPayload != null) {
            order.setTotalAmount(SalePricing.total(order.getTotalAmount(),
                    SaleTermsMapper.read(termsPayload, objectMapper)));
        }
        try {
            return transactionTemplate.execute(transaction -> orderRepository.saveAndFlush(order).getId());
        } catch (DataIntegrityViolationException exception) {
            Order saved = orderRepository.findByLeadId(leadId).orElseThrow(() -> exception);
            validateSameRequest(saved, hash, language);
            return saved.getId();
        }
    }

    @Override
    public Map<Long, OrderStatus> getLeadOrderStatuses(List<Long> orderIds, AppLanguage language) {
        Long profileId = SpringSecurityUtil.getProfileId();
        Set<Long> verifiedCompanies = new HashSet<>();
        Map<Long, OrderStatus> statuses = new HashMap<>();
        for (Order order : orderRepository.findAllById(orderIds)) {
            if (order.getLeadId() == null) {
                continue;
            }
            if (!profileId.equals(order.getBuyerId())) {
                if (!SpringSecurityUtil.isSeller()) {
                    throw new AccessDeniedException(messageService.getMessage("order.order.not.owned", language));
                }
                if (verifiedCompanies.add(order.getCompanyId())) {
                    requireActiveCompanyOwner(order.getCompanyId(), profileId, language);
                }
            }
            statuses.put(order.getId(), order.getStatus());
        }
        return statuses;
    }
}
