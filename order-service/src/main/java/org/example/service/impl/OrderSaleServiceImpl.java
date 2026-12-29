package org.example.service.impl;
import org.example.exp.AppBadException;
import org.example.mapper.SaleTermsMapper;
import org.example.utils.SalePricing;
import org.example.exp.AppNotFoundException;
import org.example.exp.AppConflictException;
import org.springframework.security.access.AccessDeniedException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import lombok.extern.slf4j.Slf4j;
import org.example.client.*;
import org.example.dto.order.*;
import org.example.entity.*;
import org.example.enums.OrderStatus;
import org.example.enums.AppLanguage;
import org.example.service.ResourceBundleService;
import org.example.service.OrderSaleService;
import org.example.service.OrderService;
import org.example.exp.AppServiceUnavailableException;
import org.example.exp.OrderException;
import org.example.repository.*;
import org.example.utils.SpringSecurityUtil;
import org.example.utils.OrderRequestUtils;
import org.example.utils.OrderPaymentTotals;
import org.springframework.stereotype.Service;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.web.multipart.MultipartFile;
import org.example.repository.BuyerReceiptStore.Receipt;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.util.*;

@Service
@Slf4j
public class OrderSaleServiceImpl implements OrderSaleService {
    private static final int RECOVERY_BATCH_SIZE = 100;
    private final OrderRepository orders;
    private final OrderInvoiceRepository invoices;
    private final OrderService orderService;
    private final CompanyClient companies;
    private final SaleCustomerClient customers;
    private final SellerWorkflowClient leads;
    private final SaleFileClient files;
    private final ControlClient control;
    private final ObjectMapper json;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final ResourceBundleService messageService;
    private final OrderPaymentRepository payments;
    private final BuyerReceiptStore receipts;

    public OrderSaleServiceImpl(OrderRepository orders, OrderInvoiceRepository invoices, OrderService orderService,
                            CompanyClient companies, SaleCustomerClient customers, SellerWorkflowClient leads, SaleFileClient files,
                            ControlClient control, ObjectMapper json, Clock clock, PlatformTransactionManager transactions,
                            ResourceBundleService messageService, OrderPaymentRepository payments, BuyerReceiptStore receipts) {
        this.orders = orders;
        this.invoices = invoices;
        this.orderService = orderService;
        this.companies = companies;
        this.customers = customers;
        this.leads = leads;
        this.files = files;
        this.control = control;
        this.json = json;
        this.clock = clock;
        this.messageService = messageService;
        this.payments = payments;
        this.receipts = receipts;
        this.tx = new TransactionTemplate(transactions);
    }

    @Override
    public CheckoutResponse checkout(Long id, Long customerId, String auth, AppLanguage language) {
        Order order = authorized(id, true, language);
        OrderResponse response = orderService.get(id, language);
        if (response.status() != OrderStatus.RESERVED && response.status() != OrderStatus.FINALIZING) {
            throw new AppConflictException(messageService.getMessage("sale.state.invalid", language));
        }
        List<ControlClient.Availability> available;
        try {
            available = control.availability(id, order.getCompanyId(), language.name());
        } catch (FeignException ex) {
            throw unavailable("control.availability", ex, language);
        }
        if (available == null || available.size() != response.items().size()
                || !new HashSet<>(available.stream().map(ControlClient.Availability::productId).toList())
                .equals(new HashSet<>(response.items().stream().map(OrderResponse.Item::productId).toList()))) {
            throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language), "operation=control.availability failure=invalid_response");
        }
        SaleCustomerClient.Customer customer = null;
        Long selectedCustomerId = customerId != null ? customerId : order.getCustomerId();
        if (selectedCustomerId != null) {
            customer = customer(selectedCustomerId, order.getCompanyId(), auth, language);
        }
        return new CheckoutResponse(response, available, List.of(SaleRequest.PaymentMethod.values()), customer);
    }

    @Override
    public InvoiceResponse complete(Long id, SaleRequest request, String auth, AppLanguage language) {
        Order order = authorized(id, true, language);
        request = SaleTermsMapper.merge(request, order,
                SaleTermsMapper.read(order.getSaleTerms(), json));
        new SaleRequestValidator(messageService).validate(request, language);
        String requestHash = resolveRequestHash(id, request);
        if (needsSalePlan(id, request.idempotencyKey(), requestHash, language)) {
            OrderResponse current = orderService.get(id, language);
            if (current.status() == OrderStatus.RESERVED) {
                var customer = loadInvoiceCustomer(order, request, auth, language);
                InvoiceResponse invoice = buildInvoice(order, request, customer, auth, language);
                Long debtorId = customer == null ? null : customer.buyerId();
                saveSalePlan(id, request.idempotencyKey(), requestHash, invoice, debtorId, language);
            } else if (needsSalePlan(id, request.idempotencyKey(), requestHash, language)) {
                throw new AppConflictException(messageService.getMessage("sale.state.invalid", language));
            }
        }
        InvoiceResponse result = finish(id, language);
        if (result == null) {
            throw new AppConflictException(messageService.getMessage("sale.stock.changed", language));
        }
        return result;
    }

    private boolean needsSalePlan(Long orderId, String idempotencyKey, String requestHash, AppLanguage language) {
        OrderInvoice existing = invoices.findById(orderId).orElse(null);
        if (existing == null) {
            return true;
        }
        boolean sameKey = existing.getIdempotencyKey().equals(idempotencyKey.strip());
        if ("FAILED".equals(existing.getStatus())) {
            if (sameKey) {
                throw new AppConflictException(messageService.getMessage("sale.attempt.failed", language));
            }
            return true;
        }
        if (!sameKey || !existing.getRequestHash().equals(requestHash)) {
            throw new AppConflictException(messageService.getMessage("order.idempotency.conflict", language));
        }
        return false;
    }

    private void saveSalePlan(Long orderId, String idempotencyKey, String requestHash, InvoiceResponse invoice,
                              Long debtorId, AppLanguage language) {
        tx.executeWithoutResult(transaction -> {
            Order order = lock(orderId, language);
            if (!needsSalePlan(orderId, idempotencyKey, requestHash, language)) {
                return;
            }
            if (order.getStatus() != OrderStatus.RESERVED) {
                throw new AppConflictException(messageService.getMessage("sale.state.invalid", language));
            }
            OrderInvoice plan = new OrderInvoice();
            plan.setOrderId(orderId);
            plan.setIdempotencyKey(idempotencyKey.strip());
            plan.setRequestHash(requestHash);
            plan.setPayload(write(invoice));
            plan.setDebtorId(debtorId);
            plan.setStatus("PENDING");
            invoices.saveAndFlush(plan);
            order.setStatus(OrderStatus.FINALIZING);
            order.setUpdatedAt(clock.instant());
        });
    }

    @Override
    public InvoiceResponse invoice(Long id, AppLanguage language) {
        authorized(id, false, language);
        OrderInvoice invoice = invoices.findById(id).filter(i -> "ISSUED".equals(i.getStatus()))
                .orElseThrow(() -> new AppNotFoundException(messageService.getMessage("sale.invoice.missing", language)));
        InvoiceResponse response = read(invoice.getPayload());
        if (response.companyName() == null || response.companyName().isBlank()) {
            response = response.withCompanyName(companyName(response.companyId()));
        }
        return OrderPaymentTotals.apply(response, payments.sumByOrderId(id));
    }

    @Override
    public OrderPaymentsResponse payments(Long orderId, AppLanguage language) {
        authorized(orderId, false, language);
        return tx.execute(transaction -> {
            lock(orderId, language);
            return paymentHistory(issuedInvoice(orderId, language));
        });
    }

    @Override
    public OrderPaymentsResponse addPayment(Long orderId, OrderPaymentRequest request,
                                            String authorization, AppLanguage language) {
        authorized(orderId, true, language);
        List<String> receipts = request.attachmentIds().stream().map(String::strip).distinct().sorted().toList();
        String receiptPayload = write(receipts);
        return tx.execute(transaction -> {
            Order order = lock(orderId, language);
            InvoiceResponse invoice = issuedInvoice(orderId, language);
            OrderPayment previous = payments.findByOrderIdAndIdempotencyKey(
                    orderId, request.idempotencyKey().strip()).orElse(null);
            if (previous != null) {
                if (previous.getReceiptCount() != 0 || previous.getAmount().compareTo(request.amount()) != 0
                        || previous.getPaymentMethod() != request.paymentMethod()
                        || !previous.getAttachmentIds().equals(receiptPayload)) {
                    throw new AppConflictException(messageService.getMessage("order.idempotency.conflict", language));
                }
                return paymentHistory(invoice);
            }
            if (order.getStatus() != OrderStatus.SHIPPED
                    || invoice.paymentMethod() != SaleRequest.PaymentMethod.CREDIT || invoice.customerId() == null) {
                throw new AppConflictException(messageService.getMessage("payment.state.invalid", language));
            }
            if (request.paymentMethod() == SaleRequest.PaymentMethod.CREDIT) {
                throw new AppBadException(messageService.getMessage("payment.method.invalid", language));
            }
            checkBalance(invoice, request.amount(), language);
            if (payments.existsByOrderIdAndReviewStatus(orderId, "PENDING")) {
                throw new AppConflictException(messageService.getMessage("payment.claim.pending", language));
            }
            validateReceiptFiles(receipts, authorization, language, true);
            OrderPayment payment = new OrderPayment();
            payment.setOrderId(orderId);
            payment.setIdempotencyKey(request.idempotencyKey().strip());
            payment.setAmount(request.amount());
            payment.setPaymentMethod(request.paymentMethod());
            payment.setAttachmentIds(receiptPayload);
            payment.setCreatedBy(SpringSecurityUtil.getProfileId());
            payment.setCreatedAt(clock.instant());
            payments.saveAndFlush(payment);
            order.setUpdatedAt(clock.instant());
            return paymentHistory(invoice);
        });
    }

    @Override
    public List<OrderPaymentsResponse> myDebts(AppLanguage language) {
        Long profile = SpringSecurityUtil.getProfileId();
        Map<Long, Boolean> owned = new HashMap<>();
        List<InvoiceResponse> credit = invoices.findIssuedByBuyer(profile).stream()
                .map(row -> read(row.getPayload()))
                .filter(invoice -> invoice.paymentMethod() == SaleRequest.PaymentMethod.CREDIT)
                .filter(invoice -> !SpringSecurityUtil.isSeller() || !owned.computeIfAbsent(invoice.companyId(),
                        companyId -> isOwnCompany(companyId, profile, language)))
                .toList();
        return histories(credit);
    }

    @Override
    public List<OrderPaymentsResponse> pendingReviews(Long companyId, AppLanguage language) {
        if (!isOwnCompany(companyId, SpringSecurityUtil.getProfileId(), language)) {
            throw new AccessDeniedException(messageService.getMessage("order.access.denied", language));
        }
        List<InvoiceResponse> pending = invoices.findPendingReviews(companyId).stream()
                .map(row -> read(row.getPayload())).toList();
        return histories(pending).stream()
                .filter(row -> row.payments().stream().anyMatch(p -> "PENDING".equals(p.type())))
                .toList();
    }

    private List<OrderPaymentsResponse> histories(List<InvoiceResponse> credit) {
        if (credit.isEmpty()) {
            return List.of();
        }
        var entries = payments.findByOrderIdInOrderByCreatedAtAscIdAsc(
                credit.stream().map(InvoiceResponse::orderId).toList());
        var byOrder = entries.stream().collect(java.util.stream.Collectors.groupingBy(OrderPayment::getOrderId));
        return credit.stream().map(invoice -> paymentHistory(invoice,
                byOrder.getOrDefault(invoice.orderId(), List.of()))).toList();
    }

    private boolean isOwnCompany(Long companyId, Long profile, AppLanguage language) {
        try {
            CompanyClient.Ownership owner = companies.ownership(companyId, profile);
            if (owner == null || !companyId.equals(owner.companyId())) {
                throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language),
                        "operation=company.ownership failure=invalid_response");
            }
            return owner.owner();
        } catch (FeignException ex) {
            throw unavailable("company.ownership", ex, language);
        }
    }

    private void requireDebtor(Long orderId, AppLanguage language) {
        Long profile = SpringSecurityUtil.getProfileId();
        OrderInvoice row = invoices.findById(orderId).filter(i -> "ISSUED".equals(i.getStatus()))
                .orElseThrow(() -> new AppNotFoundException(messageService.getMessage("sale.invoice.missing", language)));
        Long debtor = row.getDebtorId() == null ? read(row.getPayload()).buyerId() : row.getDebtorId();
        if (!profile.equals(debtor)) {
            throw new AccessDeniedException(messageService.getMessage("order.access.denied", language));
        }
        if (SpringSecurityUtil.isSeller() && isOwnCompany(read(row.getPayload()).companyId(), profile, language)) {
            throw new AccessDeniedException(messageService.getMessage("order.access.denied", language));
        }
    }

    @Override
    public OrderPaymentsResponse submitPayment(Long orderId, BuyerPaymentRequest request, AppLanguage language) {
        requireDebtor(orderId, language);
        if (request.paymentMethod() == SaleRequest.PaymentMethod.CREDIT) {
            throw new AppBadException(messageService.getMessage("payment.method.invalid", language));
        }
        List<Receipt> files = readReceipts(request.files(), language);
        return tx.execute(transaction -> {
            Order order = lock(orderId, language);
            InvoiceResponse invoice = issuedInvoice(orderId, language);
            String key = request.idempotencyKey().strip();
            OrderPayment previous = payments.findByOrderIdAndIdempotencyKey(orderId, key).orElse(null);
            if (previous != null) {
                if (!sameClaim(previous, request, files)) {
                    throw new AppConflictException(messageService.getMessage("order.idempotency.conflict", language));
                }
                return paymentHistory(invoice);
            }
            if (order.getStatus() != OrderStatus.SHIPPED || invoice.paymentMethod() != SaleRequest.PaymentMethod.CREDIT
                    || invoice.customerId() == null) {
                throw new AppConflictException(messageService.getMessage("payment.state.invalid", language));
            }
            if (payments.existsByOrderIdAndReviewStatus(orderId, "PENDING")) {
                throw new AppConflictException(messageService.getMessage("payment.claim.pending", language));
            }
            checkBalance(invoice, request.amount(), language);
            OrderPayment payment = new OrderPayment();
            payment.setOrderId(orderId);
            payment.setIdempotencyKey(key);
            payment.setPaymentMethod(request.paymentMethod());
            payment.setAmount(request.amount());
            payment.setCreatedBy(SpringSecurityUtil.getProfileId());
            payment.setCreatedAt(clock.instant());
            payment.setAttachmentIds("[]");
            if (request.paymentDate() != null && request.paymentDate().isAfter(saleDate())) {
                throw new AppBadException(messageService.getMessage("payment.date.invalid", language));
            }
            payment.setPaymentDate(request.paymentDate());
            payment.setOperationNumber(OrderRequestUtils.normalizeText(request.operationNumber()));
            payment.setReviewStatus("PENDING");
            payment.setReceiptCount(files.size());
            payments.saveAndFlush(payment);
            receipts.save(payment.getId(), files);
            return paymentHistory(invoice);
        });
    }

    private boolean sameClaim(OrderPayment payment, BuyerPaymentRequest request, List<Receipt> files) {
        if (!payment.getCreatedBy().equals(SpringSecurityUtil.getProfileId())
                || payment.getReceiptCount() != files.size() || payment.getPaymentMethod() != request.paymentMethod()
                || !Objects.equals(payment.getPaymentDate(), request.paymentDate())
                || !Objects.equals(payment.getOperationNumber(), OrderRequestUtils.normalizeText(request.operationNumber()))
                || payment.getAmount().compareTo(request.amount()) != 0) {
            return false;
        }
        for (int i = 0; i < files.size(); i++) {
            Receipt saved = receipts.find(payment.getId(), i).orElse(null);
            if (saved == null || !Arrays.equals(saved.bytes(), files.get(i).bytes())) {
                return false;
            }
        }
        return true;
    }

    private void checkBalance(InvoiceResponse invoice, BigDecimal amount, AppLanguage language) {
        InvoiceResponse current = OrderPaymentTotals.apply(invoice, payments.sumByOrderId(invoice.orderId()));
        if (amount.compareTo(current.remainingAmount()) > 0) {
            throw new AppConflictException(messageService.getMessage("payment.amount.exceeds", language));
        }
    }

    @Override
    public OrderPaymentsResponse reviewPayment(Long orderId, Long paymentId, BuyerPaymentRequest.Review review,
                                               AppLanguage language) {
        boolean approved = review.approved();
        String reason = approved ? null : OrderRequestUtils.normalizeText(review.rejectionReason());
        if (!approved && reason == null) {
            throw new AppBadException(messageService.getMessage("payment.reason.required", language));
        }
        authorized(orderId, true, language);
        return tx.execute(transaction -> {
            Order order = lock(orderId, language);
            InvoiceResponse invoice = issuedInvoice(orderId, language);
            OrderPayment payment = claim(orderId, paymentId, language);
            String status = approved ? "CONFIRMED" : "REJECTED";
            if (status.equals(payment.getReviewStatus())) {
                return paymentHistory(invoice);
            }
            if (!"PENDING".equals(payment.getReviewStatus()) || payment.getCreatedBy().equals(SpringSecurityUtil.getProfileId())) {
                throw new AppConflictException(messageService.getMessage("payment.state.invalid", language));
            }
            if (approved) {
                checkBalance(invoice, payment.getAmount(), language);
            }
            payment.setReviewStatus(status);
            payment.setReviewedAt(clock.instant());
            payment.setRejectionReason(reason);
            payments.saveAndFlush(payment);
            order.setUpdatedAt(clock.instant());
            return paymentHistory(invoice);
        });
    }

    private OrderPayment claim(Long orderId, Long paymentId, AppLanguage language) {
        return payments.findByIdAndOrderId(paymentId, orderId).filter(p -> p.getReceiptCount() > 0)
                .orElseThrow(() -> new AppNotFoundException(messageService.getMessage("sale.invoice.missing", language)));
    }

    @Override
    public ResponseEntity<byte[]> receipt(Long orderId, Long paymentId, int index, AppLanguage language) {
        authorized(orderId, false, language);
        claim(orderId, paymentId, language);
        Receipt file = receipts.find(paymentId, index)
                .orElseThrow(() -> new AppNotFoundException(messageService.getMessage("sale.invoice.missing", language)));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.mime()))
                .header("Content-Disposition", "attachment")
                .header("Cache-Control", "private, no-store")
                .header("X-Content-Type-Options", "nosniff").body(file.bytes());
    }

    private List<Receipt> readReceipts(List<MultipartFile> files, AppLanguage language) {
        List<Receipt> result = new ArrayList<>();
        long total = 0;
        for (MultipartFile file : files) {
            total += file.getSize();
            if (file.isEmpty() || file.getSize() > 2 * 1024 * 1024 || total > 3 * 1024 * 1024) {
                throw new AppBadException(messageService.getMessage("sale.attachments.invalid", language));
            }
            try {
                byte[] bytes = file.getBytes();
                String mime = BuyerReceiptType.detect(bytes);
                if (mime == null || !mime.equals(file.getContentType())) {
                    throw new AppBadException(messageService.getMessage("sale.attachments.invalid", language));
                }
                result.add(new Receipt(mime, bytes));
            } catch (java.io.IOException e) {
                throw new AppBadException(messageService.getMessage("sale.attachments.invalid", language));
            }
        }
        return result;
    }

    private InvoiceResponse issuedInvoice(Long orderId, AppLanguage language) {
        OrderInvoice invoice = invoices.findById(orderId).filter(saved -> "ISSUED".equals(saved.getStatus()))
                .orElseThrow(() -> new AppNotFoundException(messageService.getMessage("sale.invoice.missing", language)));
        return read(invoice.getPayload());
    }

    private OrderPaymentsResponse paymentHistory(InvoiceResponse invoice) {
        return paymentHistory(invoice, payments.findByOrderIdOrderByCreatedAtAscIdAsc(invoice.orderId()));
    }

    private OrderPaymentsResponse paymentHistory(InvoiceResponse invoice, List<OrderPayment> entries) {
        List<OrderPaymentsResponse.Payment> history = new ArrayList<>();
        if (invoice.paidAmount().signum() > 0) {
            boolean credit = invoice.paymentMethod() == SaleRequest.PaymentMethod.CREDIT;
            history.add(new OrderPaymentsResponse.Payment(null, credit ? "PREPAYMENT" : "SALE",
                    invoice.paidAmount(), credit ? null : invoice.paymentMethod(),
                    invoice.issuedAt(), invoice.attachmentIds(), 0, null, null, null, null));
        }
        BigDecimal additionalPaid = BigDecimal.ZERO;
        for (OrderPayment payment : entries) {
            List<String> receipts;
            try {
                receipts = json.readValue(payment.getAttachmentIds(),
                        json.getTypeFactory().constructCollectionType(List.class, String.class));
            } catch (JsonProcessingException failure) {
                throw new IllegalStateException("Invalid payment receipt history", failure);
            }
            boolean confirmed = "CONFIRMED".equals(payment.getReviewStatus());
            String type = confirmed ? "PAYMENT" : payment.getReviewStatus();
            history.add(new OrderPaymentsResponse.Payment(payment.getId(), type, payment.getAmount(),
                    payment.getPaymentMethod(), payment.getCreatedAt(), receipts, payment.getReceiptCount(),
                    payment.getPaymentDate(), payment.getOperationNumber(), payment.getRejectionReason(),
                    payment.getReviewedAt()));
            if (confirmed) {
                additionalPaid = additionalPaid.add(payment.getAmount());
            }
        }
        InvoiceResponse current = OrderPaymentTotals.apply(invoice, additionalPaid);
        return new OrderPaymentsResponse(invoice.orderId(), invoice.orderNumber(), invoice.number(),
                invoice.currency(), invoice.customerId(), invoice.buyerName(), invoice.contractNumber(),
                invoice.paymentDueDate(), invoice.totalAmount(), current.paidAmount(), current.remainingAmount(),
                current.paymentStatus(), history, invoice.companyName());
    }

    // Invoked on the caller's retry and by the recovery job. No caller identity is
    // needed here: the immutable, authorized intent has already been persisted.
    private InvoiceResponse finish(Long id, AppLanguage language) {
        return tx.execute(status -> {
            Order order = lock(id, language);
            OrderInvoice plan = invoices.findById(id).orElseThrow(() -> new AppNotFoundException(messageService.getMessage("sale.invoice.missing", language)));
            if ("ISSUED".equals(plan.getStatus())) {
                return read(plan.getPayload());
            }
            if (!"PENDING".equals(plan.getStatus()) || order.getStatus() != OrderStatus.FINALIZING) {
                throw new AppConflictException(messageService.getMessage("sale.state.invalid", language));
            }
            InvoiceResponse invoice = read(plan.getPayload());
            ControlClient.Envelope response;
            try {
                response = control.complete(id, new ControlClient.SaleReservationRequest(order.getCompanyId(),
                        invoice.items().stream().map(i -> new ControlClient.Item(i.productId(), i.quantity())).toList()), language.name());
            } catch (FeignException ex) {
                // Transport/server failures leave PENDING intact, so retry can
                // confirm a remote commit whose HTTP response was lost.
                if (ex.status() == 400 || ex.status() == 409) {
                    plan.setStatus("FAILED");
                    order.setStatus(OrderStatus.RESERVED);
                    return null;
                }
                throw unavailable("control.complete", ex, language);
            }
            if (response == null || !response.success() || response.data() == null
                    || !id.equals(response.data().orderId()) || !order.getCompanyId().equals(response.data().companyId())) {
                throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language), "operation=control.complete failure=invalid_response");
            }
            if (!"COMMITTED".equals(response.data().status())) {
                plan.setStatus("FAILED");
                if ("EXPIRED".equals(response.data().status())) {
                    order.setStatus(OrderStatus.EXPIRED);
                } else {
                    order.setStatus(OrderStatus.CANCELLED);
                }
                return null;
            }
            applyCompletedSale(order, invoice, response.data().id());
            plan.setStatus("ISSUED");
            return invoice;
        });
    }

    private void applyCompletedSale(Order order, InvoiceResponse invoice, Long reservationId) {
        Map<Long, InvoiceResponse.Item> soldItems = new HashMap<>();
        for (InvoiceResponse.Item item : invoice.items()) {
            soldItems.put(item.productId(), item);
        }
        for (OrderItem item : order.getItems()) {
            InvoiceResponse.Item sold = soldItems.get(item.getProductId());
            item.setQuantity(sold.quantity());
            BigDecimal unitPrice = sold.unitPrice();
            if (sold.finalUnitPrice() != null) {
                unitPrice = sold.finalUnitPrice();
            }
            item.setUnitPrice(unitPrice);
            item.setLineAmount(sold.lineAmount());
        }
        Instant completedAt = clock.instant();
        order.setTotalAmount(invoice.totalAmount());
        order.setCustomerId(invoice.customerId());
        order.setPaymentMethod(invoice.paymentMethod());
        order.setBuyerName(invoice.buyerName());
        order.setBuyerPhone(invoice.buyerPhone());
        order.setDeliveryMethod(invoice.deliveryMethod());
        order.setReservationId(reservationId);
        order.setStatus(OrderStatus.SHIPPED);
        order.setShippedAt(completedAt);
        order.setUpdatedAt(completedAt);
        applyDelivery(order, invoice);
        if (order.getSaleTerms() != null) {
            // Kartada yakuniy sotuv shartlari ko'rinsin. Dastlabki kelishuv hash'i o'zgarmaydi.
            SaleTerms finalTerms = new SaleTerms(invoice.deliveryMethod(), invoice.buyerPhone(), invoice.deliveryAddress(),
                    invoice.longitude(), invoice.latitude(), invoice.vatMode(), invoice.vatRate(),
                    invoice.deliveryPriceMode(), invoice.deliveryAmount(), invoice.deliveryVatMode(),
                    invoice.deliveryVatRate(), invoice.vehicleNumber());
            order.setSaleTerms(SaleTermsMapper.write(finalTerms, json));
        }
    }

    @Override
    public void recover(AppLanguage language) {
        List<Long> pendingOrderIds = orders.pending(
                List.of(OrderStatus.FINALIZING), PageRequest.of(0, RECOVERY_BATCH_SIZE));
        for (Long id : pendingOrderIds) {
            try {
                finish(id, language);
            } catch (RuntimeException ex) {
                log.warn("Sale recovery deferred, orderId={}, failure={}", id, ex.getClass().getSimpleName());
                tx.executeWithoutResult(status -> lock(id, language).setUpdatedAt(clock.instant()));
            }
        }
    }

    private BigDecimal vatAmount(BigDecimal amount, SaleRequest.VatMode mode, BigDecimal rate) {
        return SalePricing.vat(amount, mode, rate);
    }

    private void applyDelivery(Order order, InvoiceResponse invoice) {
        String address = OrderRequestUtils.normalizeText(invoice.deliveryAddress());
        if (invoice.longitude() != null && invoice.latitude() != null) {
            order.setLongitude(invoice.longitude());
            order.setLatitude(invoice.latitude());
        } else if (address == null || !Objects.equals(order.getDeliveryAddress(), address)) {
            order.setLongitude(null);
            order.setLatitude(null);
        }
        order.setDeliveryAddress(address);
    }

    // Sotuv ketma-ketligi: mijoz -> tekshiruv -> mahsulotlar -> summalar -> invoice.
    private InvoiceResponse buildInvoice(Order order, SaleRequest request, SaleCustomerClient.Customer customer,
                                         String auth, AppLanguage language) {
        if (customer != null && customer.buyerId() != null && !customer.buyerId().equals(order.getBuyerId())
                && (order.getLeadId() != null || !order.getBuyerId().equals(SpringSecurityUtil.getProfileId()))) {
            throw new AppConflictException(messageService.getMessage("sale.customer.mismatch", language));
        }
        validateCreditCustomer(order, request, customer, auth, language);
        validatePaymentDueDate(request, language);
        validateSaleAttachment(request, auth, language);

        List<InvoiceResponse.Item> items = buildInvoiceItems(order, request, language);
        InvoiceTotals totals = calculateInvoiceTotals(items, request);
        return toInvoiceResponse(order, request, customer, items, totals, language);
    }

    private SaleCustomerClient.Customer loadInvoiceCustomer(
            Order order, SaleRequest request, String auth, AppLanguage language) {
        SaleCustomerClient.Customer customer = null;
        if (request.customerId() != null) {
            customer = customer(request.customerId(), order.getCompanyId(), auth, language);
        }
        return customer;
    }

    private void validateCreditCustomer(Order order, SaleRequest request,
            SaleCustomerClient.Customer customer, String auth, AppLanguage language) {
        // Qarzga sotuvda shu xaridorga tegishli shartnoma va to'lov muddati bo'lishi kerak.
        if (request.paymentMethod() == SaleRequest.PaymentMethod.CREDIT) {
            if (customer == null || blank(customer.contractNumber())) {
                throw new AppConflictException(messageService.getMessage("sale.contract.required", language));
            }
            if (request.paymentDueDate() == null
                    && (customer.paymentTermDays() == null || customer.paymentTermDays() < 1)) {
                throw new AppConflictException(messageService.getMessage("sale.contract.required", language));
            }
            if (order.getLeadId() != null) {
                SellerWorkflowClient.LeadEnvelope lead;
                try {
                    lead = leads.lead(order.getLeadId(), auth);
                } catch (FeignException ex) {
                    throw unavailable("lead.details", ex, language);
                }
                if (lead == null || lead.data() == null || !order.getBuyerId().equals(lead.data().buyerId())) {
                    throw new AppConflictException(messageService.getMessage("sale.customer.mismatch", language));
                }
                if (customer.buyerId() != null) {
                    return;
                }
                boolean sameName = customer.name() != null && customer.name().strip().equalsIgnoreCase(Objects.toString(lead.data().contactName(), "").strip());
                boolean samePhone = !blank(customer.phone()) && customer.phone().replaceAll("\\D", "")
                        .equals(Objects.toString(lead.data().contactPhone(), "").replaceAll("\\D", ""));
                if (!sameName && !samePhone) {
                    throw new AppConflictException(messageService.getMessage("sale.customer.mismatch", language));
                }
            }
        }
    }

    private void validateSaleAttachment(SaleRequest request, String auth, AppLanguage language) {
        validateReceiptFiles(request.receiptIds(), auth, language, false);
    }

    private void validateReceiptFiles(List<String> receiptIds, String auth, AppLanguage language,
                                      boolean limitIndividualFiles) {
        if (receiptIds.size() > 5) {
            throw new AppBadException(messageService.getMessage("sale.attachments.invalid", language));
        }
        long totalSize = 0;
        for (String receiptId : receiptIds) {
            SaleFileClient.Info info;
            try {
                info = files.info(receiptId, auth);
            } catch (FeignException ex) {
                throw unavailable("file.sale-info", ex, language);
            }
            if (info == null || !receiptId.equals(info.id()) || info.size() == null || info.size() <= 0
                    || !Set.of("application/pdf", "image/jpeg", "image/png", "image/webp").contains(Objects.toString(info.mimeType(), ""))) {
                throw new AppBadException(messageService.getMessage("sale.attachment.invalid", language));
            }
            totalSize += info.size();
            if (limitIndividualFiles && info.size() > 2 * 1024 * 1024) {
                throw new AppBadException(messageService.getMessage("payment.receipt.size", language));
            }
            if (totalSize > 3 * 1024 * 1024) {
                throw new AppBadException(messageService.getMessage("sale.attachments.invalid", language));
            }
        }
    }

    // Mahsulot nomi va narxlarini buyurtma blokirovkasi ichida snapshot qilamiz.
    private List<InvoiceResponse.Item> buildInvoiceItems(
            Order order, SaleRequest request, AppLanguage language) {
        return tx.execute(status -> {
            Order saved = lock(order.getId(), language);
            Map<Long, OrderItem> original = new HashMap<>();
            for (OrderItem item : saved.getItems()) {
                original.put(item.getProductId(), item);
            }
            Set<Long> seen = new HashSet<>();
            List<InvoiceResponse.Item> lines = new ArrayList<>();
            for (SaleRequest.Item item : request.items()) {
                OrderItem source = original.get(item.productId());
                if (source == null || !seen.add(item.productId())) {
                    throw new AppBadException(messageService.getMessage("sale.quantity.invalid", language));
                }
                lines.add(toInvoiceItem(source, item));
            }
            if (!seen.equals(original.keySet())) {
                throw new AppBadException(messageService.getMessage("sale.quantity.invalid", language));
            }
            lines.sort(Comparator.comparing(InvoiceResponse.Item::productId));
            return lines;
        });
    }

    private InvoiceResponse.Item toInvoiceItem(OrderItem source, SaleRequest.Item item) {
        BigDecimal percent = BigDecimal.ZERO;
        if (item.discountPercent() != null) {
            percent = item.discountPercent();
        }
        // Narxni bir marta chegiramiz. Eski so'rovlarda foiz yo'q va narx o'z holicha qoladi.
        BigDecimal finalPrice = item.unitPrice().multiply(BigDecimal.ONE.subtract(percent.movePointLeft(2)))
                .setScale(3, java.math.RoundingMode.HALF_UP);
        BigDecimal lineAmount = item.quantity().multiply(finalPrice);
        BigDecimal discountAmount = item.quantity().multiply(item.unitPrice()).subtract(lineAmount);
        return new InvoiceResponse.Item(item.productId(), source.getProductName(), item.quantity(), item.unitPrice(),
                lineAmount, percent, discountAmount, finalPrice);
    }

    private InvoiceTotals calculateInvoiceTotals(List<InvoiceResponse.Item> snapshots, SaleRequest request) {
        // 1. Mahsulotlarning boshlang'ich summasi va chegirmalarini yig'amiz.
        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal discountTotal = BigDecimal.ZERO;
        BigDecimal goodsAmount = BigDecimal.ZERO;
        for (InvoiceResponse.Item item : snapshots) {
            subtotal = subtotal.add(item.quantity().multiply(item.unitPrice()));
            discountTotal = discountTotal.add(item.discountAmount());
            goodsAmount = goodsAmount.add(item.lineAmount());
        }

        // 2. QQS chegirmadan keyingi summadan hisoblanadi.
        BigDecimal goodsVat = vatAmount(goodsAmount, request.vatMode(), request.vatRate());
        BigDecimal total = goodsAmount;
        if (request.vatMode() == SaleRequest.VatMode.EXCLUDED) {
            total = total.add(goodsVat);
        }

        // 3. Faqat EXTRA yetkazish haqi to'lovga qo'shiladi.
        BigDecimal shippingVat = BigDecimal.ZERO;
        if (request.deliveryPriceMode() == SaleRequest.DeliveryPriceMode.EXTRA) {
            BigDecimal shippingTotal = request.deliveryAmount();
            shippingVat = vatAmount(shippingTotal, request.deliveryVatMode(), request.deliveryVatRate());
            if (request.deliveryVatMode() == SaleRequest.VatMode.EXCLUDED) {
                shippingTotal = shippingTotal.add(shippingVat);
            }
            total = total.add(shippingTotal);
        }
        BigDecimal totalVat = goodsVat.add(shippingVat);
        BigDecimal amountWithoutVat = total.subtract(totalVat);

        return new InvoiceTotals(subtotal, discountTotal, totalVat, shippingVat, amountWithoutVat, total);
    }

    // Hisoblangan qiymatlarni API javobiga qo'lda joylaymiz.
    private InvoiceResponse toInvoiceResponse(Order order, SaleRequest request,
            SaleCustomerClient.Customer customer, List<InvoiceResponse.Item> snapshots,
            InvoiceTotals totals, AppLanguage language) {
        BigDecimal paidAmount = calculatePaidAmount(request, totals.totalAmount(), language);
        InvoicePayment payment = invoicePayment(request, customer, paidAmount, totals.totalAmount());
        InvoiceDelivery delivery = invoiceDelivery(order, request);
        BuyerTax buyerTax = buyerTax(order, request, customer, language);
        CompanyClient.Summary seller = companySummary(order.getCompanyId());
        // Yangi kelishuvli sotuvda rekvizitsiz chek chiqarmaymiz. Bog'liq servis tiklangach qayta urinish mumkin.
        if (order.getSaleTerms() != null || request.buyerIdentity() != null) {
            if (seller == null || blank(seller.stir())) {
                throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language),
                        "operation=company.seller-tax failure=missing_tax_identity");
            }
        }
        String sellerName = null;
        String sellerStir = null;
        if (seller != null) {
            sellerName = seller.name();
            sellerStir = seller.stir();
        }
        return new InvoiceResponse(
                "INV-" + LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).getYear() + "-" + order.getId(),
                order.getId(),
                order.getCompanyId(),
                order.getBuyerId(),
                order.getLeadId(),
                order.getCurrency(),
                request.buyerName().strip(),
                request.buyerPhone(),
                request.deliveryMethod(),
                delivery.address(),
                delivery.longitude(),
                delivery.latitude(),
                request.paymentMethod(),
                payment.status(),
                payment.customerId(),
                sellerName,
                payment.contractNumber(),
                payment.dueDate(),
                request.receiptIds().isEmpty() ? null : request.receiptIds().getFirst(),
                totals.totalAmount(),
                clock.instant(),
                snapshots,
                request.vatMode(),
                request.vatRate(),
                request.deliveryPriceMode(),
                request.deliveryAmount(),
                request.deliveryVatMode(),
                request.deliveryVatRate(),
                OrderRequestUtils.normalizeText(request.vehicleNumber()),
                totals.subtotalAmount(),
                totals.discountTotalAmount(),
                totals.vatAmount(),
                totals.deliveryVatAmount(),
                totals.amountWithoutVat(),
                sellerStir,
                buyerTax.stir(),
                buyerTax.companyId(),
                seller == null ? null : OrderRequestUtils.normalizeText(seller.logoPath()),
                request.receiptIds(),
                request.prepaymentType(),
                request.prepaymentValue(),
                paidAmount,
                totals.totalAmount().subtract(paidAmount)
            );
    }


    private LocalDate saleDate() {
        return LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Tashkent"));
    }

    private void validatePaymentDueDate(SaleRequest request, AppLanguage language) {
        LocalDate due = request.paymentDueDate();
        if (due == null) {
            return;
        }
        if (request.paymentMethod() != SaleRequest.PaymentMethod.CREDIT || due.isBefore(saleDate())) {
            throw new AppBadException(messageService.getMessage("sale.payment.due.invalid", language));
        }
    }

    private BigDecimal calculatePaidAmount(SaleRequest request, BigDecimal totalAmount, AppLanguage language) {
        BigDecimal value = request.prepaymentValue();
        if (value == null) {
            value = BigDecimal.ZERO;
        }
        if (value.signum() < 0 || (value.signum() > 0 && request.prepaymentType() == null)) {
            throw new AppBadException(messageService.getMessage("sale.prepayment.invalid", language));
        }
        if (request.paymentMethod() != SaleRequest.PaymentMethod.CREDIT) {
            if (value.signum() > 0) {
                throw new AppBadException(messageService.getMessage("sale.prepayment.invalid", language));
            }
            return totalAmount;
        }
        BigDecimal paidAmount = value;
        if (request.prepaymentType() == SaleRequest.PrepaymentType.PERCENT) {
            if (value.compareTo(new BigDecimal("100")) > 0) {
                throw new AppBadException(messageService.getMessage("sale.prepayment.invalid", language));
            }
            paidAmount = totalAmount.multiply(value).movePointLeft(2)
                    .setScale(Math.max(3, totalAmount.scale()), java.math.RoundingMode.HALF_UP);
        }
        if (paidAmount.compareTo(totalAmount) > 0) {
            throw new AppBadException(messageService.getMessage("sale.prepayment.invalid", language));
        }
        if (value.signum() > 0 && request.receiptIds().isEmpty()) {
            throw new AppBadException(messageService.getMessage("sale.prepayment.receipt.required", language));
        }
        return paidAmount;
    }

    private InvoicePayment invoicePayment(SaleRequest request, SaleCustomerClient.Customer customer,
                                          BigDecimal paidAmount, BigDecimal totalAmount) {
        LocalDate due = null;
        if (request.paymentMethod() == SaleRequest.PaymentMethod.CREDIT) {
            due = request.paymentDueDate();
            if (due == null) {
                due = saleDate().plusDays(customer.paymentTermDays());
            }
        }
        String paymentStatus = "DECLARED_PAID";
        if (request.paymentMethod() == SaleRequest.PaymentMethod.CREDIT) {
            paymentStatus = "UNPAID";
            if (paidAmount.compareTo(totalAmount) == 0) {
                paymentStatus = "PAID";
            } else if (paidAmount.signum() > 0) {
                paymentStatus = "PARTIALLY_PAID";
            }
        }
        Long customerId = null;
        String contractNumber = null;
        if (customer != null) {
            customerId = customer.id();
            contractNumber = customer.contractNumber();
        }
        return new InvoicePayment(paymentStatus, customerId, contractNumber, due);
    }

    private InvoiceDelivery invoiceDelivery(Order order, SaleRequest request) {
        String address = null;
        BigDecimal longitude = null;
        BigDecimal latitude = null;
        if (request.deliveryMethod() == SaleRequest.DeliveryMethod.DELIVERY) {
            address = OrderRequestUtils.normalizeText(request.deliveryAddress());
            longitude = request.longitude();
            latitude = request.latitude();
        }
        if (address != null && address.equals(order.getDeliveryAddress()) && longitude == null && latitude == null) {
            longitude = order.getLongitude();
            latitude = order.getLatitude();
        }
        return new InvoiceDelivery(address, longitude, latitude);
    }

    private record InvoicePayment(
            String status,
            Long customerId,
            String contractNumber,
            LocalDate dueDate
    ) {}

    private record InvoiceDelivery(
            String address,
            BigDecimal longitude,
            BigDecimal latitude
    ) {}

    // Ichki hisob natijasi. Bu record alohida API maydoni emas.
    private record InvoiceTotals(
            BigDecimal subtotalAmount,
            BigDecimal discountTotalAmount,
            BigDecimal vatAmount,
            BigDecimal deliveryVatAmount,
            BigDecimal amountWithoutVat,
            BigDecimal totalAmount
    ) {}

    private record BuyerTax(
            String stir,
            Long companyId
    ) {}

    // Customer.companyId sotuvchining kompaniyasi. Uni xaridor kompaniyasi deb ishlatmaymiz.
    private BuyerTax buyerTax(Order order, SaleRequest request, SaleCustomerClient.Customer customer, AppLanguage language) {
        String stir = null;
        Long companyId = null;
        if (customer != null) {
            stir = customer.stir();
        }
        if (request.buyerIdentity() != null) {
            SaleRequest.BuyerIdentity identity = request.buyerIdentity();
            if (identity.stir() != null) {
                String supplied = OrderRequestUtils.normalizeText(identity.stir());
                if (stir != null && !stir.equals(supplied)) {
                    throw new AppBadException(messageService.getMessage("sale.buyer.identity.invalid", language));
                }
                stir = supplied;
            }
            companyId = identity.companyId();
            if (companyId != null) {
                stir = loadBuyerCompanyStir(order, stir, companyId, language);
            }
        }
        return new BuyerTax(OrderRequestUtils.normalizeText(stir), companyId);
    }

    private String loadBuyerCompanyStir(Order order, String stir,
            Long companyId, AppLanguage language) {
        CompanyClient.Ownership ownership;
        CompanyClient.Summary buyer;
        try {
            ownership = companies.ownership(companyId, order.getBuyerId());
            buyer = companies.summary(companyId);
        } catch (FeignException ex) {
            throw unavailable("company.buyer-tax", ex, language);
        }
        if (ownership == null || !companyId.equals(ownership.companyId()) || !ownership.exists()
                || !ownership.owner() || buyer == null || !companyId.equals(buyer.id())) {
            throw new AppBadException(messageService.getMessage("sale.buyer.identity.invalid", language));
        }
        if (stir != null && !stir.equals(buyer.stir())) {
            throw new AppBadException(messageService.getMessage("sale.buyer.identity.invalid", language));
        }
        if (blank(buyer.stir())) {
            throw new AppBadException(messageService.getMessage("sale.buyer.stir.required", language));
        }
        return buyer.stir();

    }

    private String companyName(Long companyId) {
        CompanyClient.Summary company = companySummary(companyId);
        if (company != null) {
            return company.name();
        }
        return null;
    }

    private CompanyClient.Summary companySummary(Long companyId) {
        try {
            CompanyClient.Summary company = companies.summary(companyId);
            if (company != null && companyId.equals(company.id())) {
                return company;
            }
            return null;
        } catch (FeignException ex) {
            log.warn("Invoice company lookup failed, companyId={}, status={}", companyId, ex.status());
            return null;
        } catch (AppServiceUnavailableException ex) {
            log.warn("Invoice company lookup unavailable, companyId={}", companyId);
            return null;
        }
    }

    private SaleCustomerClient.Customer customer(Long id, Long companyId, String auth, AppLanguage language) {
        SaleCustomerClient.Envelope result;
        try {
            result = customers.get(id, auth);
        } catch (FeignException ex) {
            throw unavailable("customer.details", ex, language);
        }
        if (result == null || !Boolean.TRUE.equals(result.success()) || result.data() == null
                || !id.equals(result.data().id()) || !companyId.equals(result.data().companyId())) {
            throw new AccessDeniedException(messageService.getMessage("sale.customer.mismatch", language));
        }
        return result.data();
    }

    private Order authorized(Long id, boolean sellerOnly, AppLanguage language) {
        Order order = orders.findById(id).orElseThrow(() -> new AppNotFoundException(messageService.getMessage("order.order.not.found", language)));
        Long profile = SpringSecurityUtil.getProfileId();
        if (!sellerOnly) {
            Long debtorId = invoices.findById(id).filter(row -> "ISSUED".equals(row.getStatus()))
                    .map(OrderInvoice::getDebtorId).orElse(order.getBuyerId());
            if (profile.equals(debtorId)) {
                return order;
            }
        }
        if (!SpringSecurityUtil.isSeller()) {
            throw new AccessDeniedException(messageService.getMessage("order.access.denied", language));
        }
        CompanyClient.Ownership owner;
        try {
            owner = companies.ownership(order.getCompanyId(), profile);
        } catch (FeignException ex) {
            throw unavailable("company.ownership", ex, language);
        }
        if (owner == null) {
            throw new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language), "operation=company.ownership failure=invalid_response");
        }
        if (!order.getCompanyId().equals(owner.companyId()) || !owner.owner() || !owner.exists() || !owner.active()) {
            throw new AccessDeniedException(messageService.getMessage("order.access.denied", language));
        }
        return order;
    }

    private Order lock(Long id, AppLanguage language) {
        return orders.lock(id).orElseThrow(() -> new AppNotFoundException(messageService.getMessage("order.order.not.found", language)));
    }

    private String resolveRequestHash(Long orderId, SaleRequest request) {
        String currentHash = createRequestHash(request, null);
        OrderInvoice existing = invoices.findById(orderId).orElse(null);
        if (existing == null || existing.getRequestHash().equals(currentHash) || request.buyerIdentity() == null) {
            return currentHash;
        }
        // Oldingi versiya type ni hash'ga yozgan. Qolgan barcha maydonlar aynan bir xil bo'lishi shart.
        for (String oldType : List.of("INDIVIDUAL", "COMPANY")) {
            if (existing.getRequestHash().equals(createRequestHash(request, oldType))) {
                return existing.getRequestHash();
            }
        }
        return currentHash;
    }

    private String createRequestHash(SaleRequest request, String legacyType) {
        BigDecimal longitude = null;
        BigDecimal latitude = null;
        if (request.deliveryMethod() == SaleRequest.DeliveryMethod.DELIVERY) {
            longitude = normalizeDecimal(request.longitude());
            latitude = normalizeDecimal(request.latitude());
        }
        // Mahsulot tartibi va sonlarning yozilish usuli hashni o'zgartirmaydi.
        List<SaleRequest.Item> canonicalItems = new ArrayList<>();
        for (SaleRequest.Item item : request.items()) {
            BigDecimal discount = null;
            if (item.discountPercent() != null && item.discountPercent().signum() != 0) {
                discount = normalizeDecimal(item.discountPercent());
            }
            canonicalItems.add(new SaleRequest.Item(item.productId(), normalizeDecimal(item.quantity()),
                    normalizeDecimal(item.unitPrice()), discount));
        }
        canonicalItems.sort(Comparator.comparing(SaleRequest.Item::productId));
        SaleRequest canonical = new SaleRequest("", request.paymentMethod(), request.customerId(), request.buyerName().strip(),
                request.buyerPhone(), request.deliveryMethod(), request.deliveryAddress(), longitude, latitude, request.attachmentId(),
                canonicalItems,
                request.vatMode(), normalizeDecimal(request.vatRate()), request.deliveryPriceMode(),
                normalizeDecimal(request.deliveryAmount()), request.deliveryVatMode(),
                normalizeDecimal(request.deliveryVatRate()), OrderRequestUtils.normalizeText(request.vehicleNumber()), canonicalBuyer(request.buyerIdentity()),
                request.paymentDueDate(),
                request.attachmentIds(),
                request.prepaymentType(),
                normalizeDecimal(request.prepaymentValue()));
        String payload = write(canonical);
        if (legacyType != null && canonical.buyerIdentity() != null) {
            com.fasterxml.jackson.databind.node.ObjectNode root = json.valueToTree(canonical);
            com.fasterxml.jackson.databind.node.ObjectNode oldIdentity = json.createObjectNode();
            oldIdentity.put("type", legacyType);
            oldIdentity.setAll((com.fasterxml.jackson.databind.node.ObjectNode) root.get("buyerIdentity"));
            root.set("buyerIdentity", oldIdentity);
            payload = write(root);
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private SaleRequest.BuyerIdentity canonicalBuyer(SaleRequest.BuyerIdentity identity) {
        if (identity == null) {
            return null;
        }
        return new SaleRequest.BuyerIdentity(OrderRequestUtils.normalizeText(identity.stir()), identity.companyId());
    }

    // 12 va 12.00 bir xil qiymat. Qayta so'rovda bekorga konflikt chiqmasin.
    private BigDecimal normalizeDecimal(BigDecimal value) {
        if (value == null) {
            return null;
        }
        return value.stripTrailingZeros();
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Sale serialization failed", ex);
        }
    }

    private InvoiceResponse read(String value) {
        try {
            return json.readValue(value, InvoiceResponse.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Sale snapshot invalid", ex);
        }
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }


    private OrderException unavailable(String operation, FeignException ex, AppLanguage language) {
        return new AppServiceUnavailableException(messageService.getMessage("order.dependency.unavailable", language), "operation=" + operation + " upstream_status=" + ex.status());
    }
}
