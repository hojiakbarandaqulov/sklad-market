package org.example;

import com.fasterxml.jackson.databind.*;
import feign.*;
import org.example.client.*;
import org.example.enums.OrderStatus;
import org.example.entity.Order;
import org.example.repository.OrderRepository;
import org.example.service.OrderService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderApiTest {
    @MockitoBean SellerWorkflowClient leadWorkflow;
    @MockitoBean SaleCustomerClient saleCustomers;
    @MockitoBean SaleFileClient saleFiles;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired OrderRepository orders;
    @Autowired OrderService service;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean ProductClient products;
    @MockitoBean CompanyClient companies;
    @MockitoBean ControlClient control;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean Clock clock;
    final Instant now = Instant.parse("2026-11-02T10:00:00Z");
    Map<Long, String> remoteStates;

    @BeforeEach void setup() {
        jdbc.update("DELETE FROM order_payments");
        jdbc.update("DELETE FROM order_invoices");
        orders.deleteAll(); remoteStates = new ConcurrentHashMap<>();
        when(clock.instant()).thenReturn(now);
        when(decoder.decode("buyer")).thenReturn(token("buyer", 7L, "BUYER"));
        when(decoder.decode("other")).thenReturn(token("other", 8L, "BUYER"));
        when(decoder.decode("seller")).thenReturn(token("seller", 42L, "SELLER"));
        when(decoder.decode("stranger")).thenReturn(token("stranger", 77L, "SELLER"));
        when(decoder.decode("service")).thenReturn(token("service", null, "CONTROL_ORDER_WRITE"));
        when(decoder.decode("no-profile")).thenReturn(token("no-profile", null, "BUYER"));
        when(products.get(100L)).thenReturn(product(100L, 1L, "UZS", "12500.125", true));
        when(products.get(101L)).thenReturn(product(101L, 1L, "UZS", "4000", true));
        when(companies.ownership(anyLong(), anyLong())).thenAnswer(call ->
                new CompanyClient.Ownership(call.getArgument(0), true, Objects.equals(call.getArgument(1), 42L), true));
        when(control.reserve(anyLong(), any(), anyString())).thenAnswer(call -> {
            Long id = call.getArgument(0); remoteStates.putIfAbsent(id, "ACTIVE"); return reservation(id);
        });
        when(control.get(anyLong(), anyLong(), anyString())).thenAnswer(call -> reservation(call.getArgument(0)));
        when(control.commit(anyLong(), anyLong(), anyString())).thenAnswer(call -> {
            Long id = call.getArgument(0); remoteStates.computeIfPresent(id, (k,v) -> v.equals("ACTIVE") ? "COMMITTED" : v);
            return reservation(id);
        });
        when(control.release(anyLong(), anyLong(), anyString())).thenAnswer(call -> {
            Long id = call.getArgument(0); remoteStates.computeIfPresent(id, (k,v) -> v.equals("ACTIVE") ? "RELEASED" : v);
            return reservation(id);
        });
    }

    @Test void createTakesServerPriceAndLinksReservationToOrder() throws Exception {
        var data = data(call(post("/api/v1/orders").content(payload("new", "2.125")), "buyer", 200));
        assertThat(data.path("status").asText()).isEqualTo("RESERVED");
        assertThat(data.path("orderNumber").asText()).isEqualTo("ORD-" + data.path("id").asLong());
        assertThat(data.path("buyerId").asLong()).isEqualTo(7);
        Order savedOrder = orders.findById(data.path("id").asLong()).orElseThrow();
        assertThat(savedOrder.getLongitude()).isEqualByComparingTo("69.240073");
        assertThat(savedOrder.getLatitude()).isEqualByComparingTo("41.299496");
        assertThat(data.path("longitude").decimalValue()).isEqualByComparingTo("69.240073");
        assertThat(data.path("latitude").decimalValue()).isEqualByComparingTo("41.299496");
        assertThat(data.path("totalAmount").decimalValue()).isEqualByComparingTo("26562.765625");
        assertThat(data.path("items").get(0).path("unitPrice").decimalValue()).isEqualByComparingTo("12500.125");
        verify(control).reserve(eq(data.path("id").asLong()), argThat(r -> r.companyId().equals(1L)
                && r.buyerId().equals(7L) && r.items().getFirst().productId().equals(100L)
                && r.expiresAt().equals(now.plus(Duration.ofDays(1)))), anyString());
    }

    @Test void retryKeepsOriginalPriceAndOrderAndRejectsDifferentRequestWithSameKey() throws Exception {
        long id = create("retry", "2");
        when(products.get(100L)).thenReturn(product(100L, 1L, "UZS", "99999", true));
        assertThat(create("retry", "2.000")).isEqualTo(id);
        assertThat(orders.count()).isEqualTo(1);
        verify(products, times(1)).get(100L);
        verify(control, times(1)).reserve(eq(id), any(), anyString());
        call(post("/api/v1/orders").content(payload("retry", "3")), "buyer", 409);
        call(post("/api/v1/orders").content(payload("retry", "2").replace("69.240073", "69.240074")), "buyer", 409);
    }

    @Test void createRejectsMissingOrOutOfRangeCoordinates() throws Exception {
        String request = payload("coordinates", "2");
        call(post("/api/v1/orders").content(request.replace("69.240073", "null")), "buyer", 400);
        call(post("/api/v1/orders").content(request.replace("41.299496", "90.0000001")), "buyer", 400);
        call(post("/api/v1/orders").content(request.replace("69.240073", "69.24007301")), "buyer", 400);
        assertThat(orders.count()).isZero();
    }

    @Test void sellerCanShipAndRetryButBuyerAndOtherSellerCannot() throws Exception {
        long id = create("ship", "2");
        call(post(root(id) + "/ship"), "buyer", 403);
        call(post(root(id) + "/ship"), "stranger", 403);
        assertThat(data(call(post(root(id) + "/ship"), "seller", 200)).path("status").asText()).isEqualTo("SHIPPED");
        call(post(root(id) + "/ship"), "seller", 200);
        verify(control, times(1)).commit(id, 1L, "UZ");
        call(post(root(id) + "/cancel"), "buyer", 409);
    }

    @Test void buyerOrOwnerCanCancelAndRepeatedCancellationDoesNotReleaseAgain() throws Exception {
        long id = create("cancel", "2");
        call(post(root(id) + "/cancel"), "other", 403);
        call(post(root(id) + "/cancel"), "stranger", 403);
        assertThat(data(call(post(root(id) + "/cancel"), "buyer", 200)).path("status").asText()).isEqualTo("CANCELLED");
        call(post(root(id) + "/cancel"), "seller", 200);
        verify(control, times(1)).release(id, 1L, "UZ");
        call(post(root(id) + "/ship"), "seller", 409);
    }

    @Test void detailsAndListsNeverExposeOtherBuyersOrOtherSellersOrders() throws Exception {
        long id = create("private", "1");
        call(get(root(id)), "other", 403); call(get(root(id)), "stranger", 403);
        call(get(root(id)), "seller", 200); call(get(root(id)), "buyer", 200);
        assertThat(data(call(get("/api/v1/orders"), "other", 200)).path("totalElements").asInt()).isZero();
        assertThat(data(call(get("/api/v1/orders/seller?companyId=1"), "seller", 200)).path("totalElements").asInt()).isEqualTo(1);
        call(get("/api/v1/orders/seller?companyId=1"), "stranger", 403);
        call(get("/api/v1/orders/seller?companyId=1"), "buyer", 403);
        call(get("/api/v1/orders/seller"), "seller", 400);
        call(get("/api/v1/orders/999999"), "buyer", 404);
    }

    @Test void creationRejectsMixedCompaniesCurrenciesDuplicateProductsHiddenCardsAndBelowMinimum() throws Exception {
        when(products.get(101L)).thenReturn(product(101L, 2L, "UZS", "4000", true));
        call(post("/api/v1/orders").content(twoItems("mixed")), "buyer", 400);
        when(products.get(101L)).thenReturn(product(101L, 1L, "USD", "4000", true));
        call(post("/api/v1/orders").content(twoItems("currency")), "buyer", 400);
        call(post("/api/v1/orders").content(twoItems("duplicate").replace("101", "100")), "buyer", 400);
        when(products.get(100L)).thenReturn(product(100L, 1L, "UZS", "100", false));
        call(post("/api/v1/orders").content(payload("hidden", "2")), "buyer", 409);
        when(products.get(100L)).thenReturn(new ProductClient.ProductSnapshot(100L, 1L, 42L, "Steel", new BigDecimal("100"), "UZS", 5L, true));
        call(post("/api/v1/orders").content(payload("min", "2")), "buyer", 400);
        assertThat(orders.count()).isZero(); verify(control, never()).reserve(anyLong(), any(), anyString());
    }

    @Test void missingCompanyVerificationFailsClosed() throws Exception {
        when(companies.ownership(1L, 42L)).thenReturn(null);
        call(post("/api/v1/orders").content(payload("company", "2")), "buyer", 503);
        assertThat(orders.count()).isZero(); verify(control, never()).reserve(anyLong(), any(), anyString());
    }

    @Test void insufficientStockPersistsRejectedOrderWithoutReportingSuccess() throws Exception {
        when(control.reserve(anyLong(), any(), anyString())).thenThrow(failure(409));
        call(post("/api/v1/orders").content(payload("insufficient", "2")), "buyer", 409);
        assertThat(orders.findAll().getFirst().getStatus()).isEqualTo(OrderStatus.REJECTED);
        call(post("/api/v1/orders").content(payload("insufficient", "2")), "buyer", 409);
        verify(control, times(1)).reserve(anyLong(), any(), anyString());
    }

    @Test void lostReserveResponseLeavesDurableIntentAndRetriesSameOrderId() throws Exception {
        AtomicBoolean first = new AtomicBoolean(true);
        when(control.reserve(anyLong(), any(), anyString())).thenAnswer(call -> {
            Long id = call.getArgument(0); remoteStates.putIfAbsent(id, "ACTIVE");
            if (first.getAndSet(false)) throw failure(503);
            return reservation(id);
        });
        call(post("/api/v1/orders").content(payload("timeout", "2")), "buyer", 503);
        var saved = orders.findAll().getFirst(); assertThat(saved.getStatus()).isEqualTo(OrderStatus.RESERVING);
        assertThat(create("timeout", "2")).isEqualTo(saved.getId());
        assertThat(orders.count()).isEqualTo(1); verify(control, times(2)).reserve(eq(saved.getId()), any(), anyString());
    }

    @Test void lostCommitResponseIsRecoveredWithoutCreatingAnotherOrder() throws Exception {
        long id = create("commit-timeout", "2"); AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(call -> {
            remoteStates.put(id, "COMMITTED");
            if (first.getAndSet(false)) throw failure(503);
            return reservation(id);
        }).when(control).commit(id, 1L, "UZ");
        call(post(root(id) + "/ship"), "seller", 503);
        assertThat(orders.findById(id).orElseThrow().getStatus()).isEqualTo(OrderStatus.SHIPPING);
        service.recover(org.example.enums.AppLanguage.UZ);
        assertThat(orders.findById(id).orElseThrow().getStatus()).isEqualTo(OrderStatus.SHIPPED);
        call(post(root(id) + "/ship"), "seller", 200);
        verify(control, times(2)).commit(id, 1L, "UZ");
    }

    @Test void lostReleaseResponseIsRecoveredAndExpiryCannotBeShipped() throws Exception {
        long id = create("release-timeout", "2"); AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(call -> {
            remoteStates.put(id, "RELEASED"); if (first.getAndSet(false)) throw failure(503); return reservation(id);
        }).when(control).release(id, 1L, "UZ");
        call(post(root(id) + "/cancel"), "buyer", 503);
        assertThat(orders.findById(id).orElseThrow().getStatus()).isEqualTo(OrderStatus.CANCELLING);
        service.recover(org.example.enums.AppLanguage.UZ);
        assertThat(orders.findById(id).orElseThrow().getStatus()).isEqualTo(OrderStatus.CANCELLED);
        long expired = create("expired", "1"); remoteStates.put(expired, "EXPIRED");
        call(post(root(expired) + "/ship"), "seller", 409);
        assertThat(orders.findById(expired).orElseThrow().getStatus()).isEqualTo(OrderStatus.EXPIRED);
        verify(control, never()).commit(expired, 1L, "UZ");
    }

    @Test void malformedOrMismatchedControlResponseDoesNotInventSuccess() throws Exception {
        when(control.reserve(anyLong(), any(), anyString())).thenReturn(new ControlClient.Envelope(true,
                new ControlClient.Reservation(1L, 999L, 99L, "ACTIVE")));
        call(post("/api/v1/orders").content(payload("mismatch", "1")), "buyer", 503);
        assertThat(orders.findAll().getFirst().getStatus()).isEqualTo(OrderStatus.RESERVING);
    }

    @Test void paginationAndFiltersCoverAllRowsAndUseTashkentCalendarDays() throws Exception {
        for (int i = 0; i < 12; i++) create("page-" + i, "1");
        var page = data(call(get("/api/v1/orders?companyId=1&status=RESERVED&page=2&perPage=5&dateFrom=2026-11-02&dateTo=2026-11-02"), "buyer", 200));
        assertThat(page.path("totalElements").asInt()).isEqualTo(12); assertThat(page.path("content").size()).isEqualTo(5);
        long id = page.path("content").get(0).path("id").asLong();
        jdbc.update("update market_orders set created_at=? where id=?", java.sql.Timestamp.from(Instant.parse("2026-11-02T19:00:00Z")), id);
        var day = data(call(get("/api/v1/orders?dateTo=2026-11-02"), "buyer", 200));
        assertThat(day.path("totalElements").asInt()).isEqualTo(11);
    }

    @Test void validationAndAuthenticationRejectInvalidRequests() throws Exception {
        call(get("/api/v1/orders"), null, 401); call(get("/api/v1/orders"), "service", 403);
        call(get("/api/v1/orders"), "no-profile", 403);
        for (String query : List.of("page=0", "perPage=101", "companyId=-1", "status=WRONG", "dateFrom=wrong", "dateFrom=2026-11-03&dateTo=2026-11-02"))
            call(get("/api/v1/orders?" + query), "buyer", 400);
        for (String amount : List.of("0", "-1", "1.0001")) call(post("/api/v1/orders").content(payload("invalid", amount)), "buyer", 400);
        call(post("/api/v1/orders").content("{}"), "buyer", 400);
        call(get("/api/v1/orders/-1"), "buyer", 400);
    }

    @Test void concurrentCreateAndShipCancelRacesHaveOneFinalOutcome() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        try {
            var created = executor.invokeAll(List.<Callable<Long>>of(() -> create("parallel", "1"), () -> create("parallel", "1")));
            long id = created.get(0).get(20, TimeUnit.SECONDS);
            assertThat(created.get(1).get(20, TimeUnit.SECONDS)).isEqualTo(id); assertThat(orders.count()).isEqualTo(1);
            var results = executor.invokeAll(List.of(
                    () -> mvc.perform(post(root(id)+"/ship").header("Authorization", "Bearer seller")).andReturn().getResponse().getStatus(),
                    () -> mvc.perform(post(root(id)+"/cancel").header("Authorization", "Bearer buyer")).andReturn().getResponse().getStatus()));
            assertThat(results.stream().map(f -> { try { return f.get(); } catch(Exception e) { throw new RuntimeException(e); } }).toList())
                    .containsExactlyInAnyOrder(200, 409);
            assertThat(orders.findById(id).orElseThrow().getStatus()).isIn(OrderStatus.SHIPPED, OrderStatus.CANCELLED);
        } finally { executor.shutdownNow(); }
    }

    private ControlClient.Envelope reservation(Long id) {
        return new ControlClient.Envelope(true, new ControlClient.Reservation(id + 1000, 1L, id, remoteStates.get(id)));
    }
    private ProductClient.ProductSnapshot product(Long id, Long company, String currency, String price, boolean orderable) {
        return new ProductClient.ProductSnapshot(id, company, 42L, "Steel-"+id, new BigDecimal(price), currency, 1L, orderable);
    }
    private long create(String key, String qty) throws Exception {
        return data(call(post("/api/v1/orders").content(payload(key, qty)), "buyer", 200)).path("id").asLong();
    }
    @Test void orderKeepsBuyerSelectionAndCheckoutLoadsSavedContract() throws Exception {
        when(saleCustomers.get(5L, "Bearer seller")).thenReturn(new SaleCustomerClient.Envelope(true,
                new SaleCustomerClient.Customer(5L, 1L, "Buyer Company", "+998901234567", "CT-5", 30)));
        var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(payload("saved-selection", "2"));
        request.put("paymentMethod", "CREDIT").put("customerId", 5).put("deliveryMethod", "PICKUP");
        var created = data(call(post("/api/v1/orders").content(json.writeValueAsString(request)), "seller", 200));
        long id = created.path("id").asLong();
        assertThat(created.path("paymentMethod").asText()).isEqualTo("CREDIT");
        assertThat(created.path("customerId").asLong()).isEqualTo(5L);
        assertThat(created.path("buyerName").asText()).isEqualTo("Buyer Company");
        assertThat(created.path("buyerPhone").asText()).isEqualTo("+998901234567");
        assertThat(created.path("deliveryMethod").asText()).isEqualTo("PICKUP");
        assertThat(orders.findById(id).orElseThrow().getCustomerId()).isEqualTo(5L);
        var pendingAccount = data(call(
                get("/internal/orders/customers/5/account").param("companyId", "1"), "seller", 200));
        assertThat(pendingAccount.path("orders").size()).isEqualTo(1);
        assertThat(pendingAccount.path("orders").get(0).path("paymentStatus").asText()).isEqualTo("PENDING_SALE");
        assertThat(pendingAccount.path("soldByCurrency").size()).isZero();
        when(control.availability(id, 1L, "UZ")).thenReturn(List.of(
                new ControlClient.Availability(100L, new BigDecimal("2"), new BigDecimal("5"), new BigDecimal("7"))));
        var checkout = data(call(get(root(id) + "/checkout"), "seller", 200));
        assertThat(checkout.path("customer").path("contractNumber").asText()).isEqualTo("CT-5");
        assertThat(checkout.path("order").path("paymentMethod").asText()).isEqualTo("CREDIT");
        when(control.complete(eq(id), any(), anyString())).thenAnswer(call -> {
            remoteStates.put(id, "COMMITTED");
            return reservation(id);
        });
        String sale = salePayload("use-saved-selection").replace("\"paymentMethod\":\"CASH\",\"buyerName\":\"Buyer\",", "");
        var invoice = data(call(post(root(id) + "/complete-sale").content(sale), "seller", 200));
        assertThat(invoice.path("paymentMethod").asText()).isEqualTo("CREDIT");
        assertThat(invoice.path("buyerName").asText()).isEqualTo("Buyer Company");
        assertThat(invoice.path("contractNumber").asText()).isEqualTo("CT-5");
        assertThat(invoice.path("orderNumber").asText()).isEqualTo("ORD-" + id);
    }

    @Test void creditNeedsContractAndCustomerMustBelongToSeller() throws Exception {
        var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(payload("credit-validation", "2"));
        request.put("paymentMethod", "CREDIT");
        call(post("/api/v1/orders").content(json.writeValueAsString(request)), "seller", 409);
        request.put("customerId", 5);
        when(saleCustomers.get(5L, "Bearer seller")).thenReturn(new SaleCustomerClient.Envelope(true,
                new SaleCustomerClient.Customer(5L, 1L, "Buyer", "123", "", 30)));
        call(post("/api/v1/orders").content(json.writeValueAsString(request)), "seller", 409);
        when(saleCustomers.get(5L, "Bearer seller")).thenReturn(new SaleCustomerClient.Envelope(true,
                new SaleCustomerClient.Customer(5L, 2L, "Other company", "123", "CT-5", 30)));
        call(post("/api/v1/orders").content(json.writeValueAsString(request)), "seller", 403);
        call(post("/api/v1/orders").content(json.writeValueAsString(request)), "buyer", 403);
        assertThat(orders.count()).isZero();
        verifyNoInteractions(control);
    }

    @Test void retryKeepsSelectionAndRejectsChangedPayment() throws Exception {
        var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(payload("selection-retry", "2"));
        request.put("paymentMethod", "CASH").put("buyerName", " Buyer ").put("buyerPhone", "123")
                .put("deliveryMethod", "PICKUP");
        var first = data(call(post("/api/v1/orders").content(json.writeValueAsString(request)), "seller", 200));
        request.put("buyerName", "Buyer");
        var retry = data(call(post("/api/v1/orders").content(json.writeValueAsString(request)), "seller", 200));
        assertThat(retry.path("id").asLong()).isEqualTo(first.path("id").asLong());
        request.put("paymentMethod", "TRANSFER");
        call(post("/api/v1/orders").content(json.writeValueAsString(request)), "seller", 409);
        assertThat(orders.count()).isEqualTo(1);
    }

    private String payload(String key, String qty) throws Exception {
        return json.writeValueAsString(Map.of("companyId", 1, "idempotencyKey", key, "deliveryAddress", "Toshkent",
                "longitude", new BigDecimal("69.240073"), "latitude", new BigDecimal("41.299496"),
                "items", List.of(Map.of("productId", 100, "quantity", new BigDecimal(qty)))));
    }
    private String twoItems(String key) throws Exception {
        return json.writeValueAsString(Map.of("companyId", 1, "idempotencyKey", key,
                "longitude", new BigDecimal("69.240073"), "latitude", new BigDecimal("41.299496"), "items", List.of(
                Map.of("productId", 100, "quantity", 2), Map.of("productId", 101, "quantity", 2))));
    }
    @Test void dependencyForbiddenStays503AndMessagesFollowLanguage() throws Exception {
        when(products.get(100L)).thenThrow(failure(403));
        for (String lang : List.of("UZ", "RU", "en-US,en;q=0.9")) {
            var result = call(post("/api/v1/orders").header("Accept-Language", lang)
                    .content(payload("localized-" + lang, "2")), "buyer", 503);
            String message = json.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                    .path("message").asText();
            assertThat(message).startsWith(lang.equals("UZ") ? "Bog'liq" : lang.equals("RU") ? "Зависимый" : "A dependent");
            assertThat(message).doesNotContain("upstream_status", "product.order-summary");
        }
    }

    @Test void serviceUsesExplicitLanguageWithoutAnHttpRequest() {
        org.springframework.context.i18n.LocaleContextHolder.setLocale(Locale.ENGLISH);
        try {
            assertThatThrownBy(() -> service.resume(Long.MAX_VALUE, org.example.enums.AppLanguage.RU))
                    .isInstanceOf(org.example.exp.AppNotFoundException.class)
                    .hasMessage("Заказ не найден");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test void reservationRequestForwardsTheSelectedLanguage() throws Exception {
        call(post("/api/v1/orders").header("Accept-Language", "RU")
                .content(payload("russian-reservation", "2")), "buyer", 200);
        verify(control).reserve(anyLong(), any(), eq("RU"));
    }

    @Test void authenticationAndValidationAreLocalized() throws Exception {
        var anonymous = call(get("/api/v1/orders").header("Accept-Language", "RU"), null, 401);
        assertThat(anonymous.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).contains("Требуется авторизация");
        var forbidden = call(get("/api/v1/orders").header("Accept-Language", "EN"), "no-profile", 403);
        assertThat(forbidden.getResponse().getContentAsString()).contains("Token has no valid profileId");
        var invalid = call(post("/api/v1/orders").header("Accept-Language", "RU").content("{}"), "buyer", 400);
        assertThat(invalid.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .contains("Некорректные поля", "Значение обязательно");
    }

    @Test void sellerSaleIssuesImmutableInvoiceAndRetriesDoNotCommitTwice() throws Exception {
        long id=create("sale-new","2");
        when(control.availability(id,1L, "UZ")).thenReturn(List.of(new ControlClient.Availability(100L,new BigDecimal("2"),new BigDecimal("5"),new BigDecimal("7"))));
        call(get(root(id)+"/checkout"),"buyer",403);
        assertThat(data(call(get(root(id)+"/checkout"),"seller",200)).path("availability").get(0).path("maxSaleQuantity").asInt()).isEqualTo(7);
        when(control.complete(eq(id),any(), anyString())).thenAnswer(c -> { remoteStates.put(id,"COMMITTED"); return reservation(id); });
        String sale=salePayload("sale-1");
        when(companies.summary(1L)).thenReturn(new CompanyClient.Summary(1L, "METAL SYSTEM"));
        var invoice=data(call(post(root(id)+"/complete-sale").content(sale),"seller",200));
        assertThat(invoice.path("companyName").asText()).isEqualTo("METAL SYSTEM");
        assertThat(invoice.path("totalAmount").decimalValue()).isEqualByComparingTo("15000");
        call(post(root(id)+"/complete-sale").content(sale),"seller",200);
        call(post(root(id)+"/complete-sale").content(sale.replace("\"unitPrice\":15000", "\"unitPrice\":15000,\"discountPercent\":0")),"seller",200);
        verify(control,times(1)).complete(eq(id),any(), anyString());
        assertThat(data(call(get(root(id)+"/invoice"),"buyer",200))).isEqualTo(invoice);
        call(get(root(id)+"/invoice"),"stranger",403);
        call(post(root(id)+"/complete-sale").content(sale.replace("15000","16000")),"seller",409);
        assertThat(data(call(get(root(id)),"buyer",200)).path("status").asText()).isEqualTo("SHIPPED");
    }

    @Test void discountedSalePersistsFinalPriceAndRejectsChangedDiscountOnRetry() throws Exception {
        long id = create("sale-discount", "2");
        when(control.complete(eq(id), any(), anyString())).thenAnswer(c -> {
            remoteStates.put(id, "COMMITTED");
            return reservation(id);
        });
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(salePayload("discount-key"));
        var item = (com.fasterxml.jackson.databind.node.ObjectNode) payload.path("items").get(0);
        item.put("discountPercent", 101);
        call(post(root(id) + "/complete-sale").content(json.writeValueAsString(payload)), "seller", 400);
        item.put("discountPercent", -1);
        call(post(root(id) + "/complete-sale").content(json.writeValueAsString(payload)), "seller", 400);
        item.put("discountPercent", 5);
        String sale = json.writeValueAsString(payload);
        var invoice = data(call(post(root(id) + "/complete-sale").content(sale), "seller", 200));
        var line = invoice.path("items").get(0);
        BigDecimal gross = line.path("quantity").decimalValue().multiply(line.path("unitPrice").decimalValue());
        assertThat(line.path("discountPercent").decimalValue()).isEqualByComparingTo("5");
        assertThat(line.path("discountAmount").decimalValue()).isEqualByComparingTo(gross.multiply(new BigDecimal("0.05")));
        assertThat(invoice.path("totalAmount").decimalValue()).isEqualByComparingTo(gross.multiply(new BigDecimal("0.95")));
        assertThat(data(call(get(root(id) + "/invoice"), "buyer", 200))).isEqualTo(invoice);
        var order = data(call(get(root(id)), "buyer", 200));
        assertThat(order.path("items").get(0).path("unitPrice").decimalValue())
                .isEqualByComparingTo(line.path("finalUnitPrice").decimalValue());
        call(post(root(id) + "/complete-sale").content(sale), "seller", 200);
        item.put("discountPercent", 6);
        call(post(root(id) + "/complete-sale").content(json.writeValueAsString(payload)), "seller", 409);
        verify(control, times(1)).complete(eq(id), any(), anyString());
    }

    @Test void lostSaleResponseRetriesSavedIntentAndRejectsOrdinaryShipping() throws Exception {
        long id=create("sale-lost","2");
        var first=new AtomicBoolean(true);
        when(control.complete(eq(id),any(), anyString())).thenAnswer(c -> {
            remoteStates.put(id,"COMMITTED"); if(first.getAndSet(false)) throw failure(503); return reservation(id);
        });
        String sale = salePayload("lost-key").replace("\"deliveryMethod\":\"PICKUP\"",
                "\"deliveryMethod\":\"DELIVERY\",\"buyerPhone\":\"+998901234567\","
                        + "\"deliveryAddress\":\"Toshkent, Chilonzor\",\"longitude\":69.21,\"latitude\":41.28");
        call(post(root(id) + "/complete-sale").content(sale.replace(",\"latitude\":41.28", "")), "seller", 400);
        call(post(root(id) + "/complete-sale").content(sale.replace("41.28", "91")), "seller", 400);
        call(post(root(id)+"/complete-sale").content(sale),"seller",503);
        assertThat(orders.findById(id).orElseThrow().getStatus()).isEqualTo(OrderStatus.FINALIZING);
        call(post(root(id)+"/ship"),"seller",409);
        call(post(root(id)+"/cancel"),"buyer",409);
        call(post(root(id) + "/complete-sale").content(sale.replace("69.21", "69.22")), "seller", 409);
        JsonNode invoice = data(call(post(root(id) + "/complete-sale").content(sale.replace("69.21", "69.2100")), "seller", 200));
        assertThat(invoice.path("longitude").decimalValue()).isEqualByComparingTo("69.21");
        assertThat(invoice.path("latitude").decimalValue()).isEqualByComparingTo("41.28");
        Order storedOrder = orders.findById(id).orElseThrow();
        assertThat(storedOrder.getLongitude()).isEqualByComparingTo("69.21");
        assertThat(storedOrder.getLatitude()).isEqualByComparingTo("41.28");
        verify(control,times(2)).complete(eq(id),any(), anyString());
        verify(control,never()).commit(eq(id),anyLong(), anyString());
    }

    @Test void creditNeedsOwnedContractAndBadDeliveryAndForeignOwnerFail() throws Exception {
        long id=create("sale-invalid","2");
        String request=salePayload("credit-key").replace("CASH","CREDIT");
        var denied=call(post(root(id)+"/complete-sale").header("Accept-Language","RU").content(request),"seller",409);
        assertThat(denied.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("Для продажи в долг");
        call(post(root(id)+"/complete-sale").content(salePayload("x")),"stranger",403);
        call(post(root(id)+"/complete-sale").content(salePayload("x").replace("PICKUP","DELIVERY")),"seller",400);
        verify(control,never()).complete(anyLong(),any(), anyString());
    }

    @Test
    void creditPrepaymentAndMultipleReceiptsAreIncludedInInvoiceAndCustomerStatistics() throws Exception {
        long orderId = create("prepayment-order", "2");
        when(saleCustomers.get(5L, "Bearer seller")).thenReturn(new SaleCustomerClient.Envelope(true,
                new SaleCustomerClient.Customer(5L, 1L, "Buyer", "123", "CONTRACT-1", 30)));
        when(saleFiles.info("first.pdf", "Bearer seller"))
                .thenReturn(new SaleFileClient.Info("first.pdf", 100L, "application/pdf"));
        when(saleFiles.info("second.png", "Bearer seller"))
                .thenReturn(new SaleFileClient.Info("second.png", 100L, "image/png"));
        when(control.complete(eq(orderId), any(), anyString())).thenAnswer(call -> {
            remoteStates.put(orderId, "COMMITTED");
            return reservation(orderId);
        });
        var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(salePayload("partial-sale"));
        request.put("paymentMethod", "CREDIT");
        request.put("customerId", 5);
        request.put("prepaymentType", "PERCENT");
        request.put("prepaymentValue", 30);
        request.putArray("attachmentIds").add("first.pdf").add("second.png");

        var invoice = data(call(post(root(orderId) + "/complete-sale")
                .content(json.writeValueAsString(request)), "seller", 200));

        assertThat(invoice.path("paidAmount").decimalValue()).isEqualByComparingTo("4500");
        assertThat(invoice.path("remainingAmount").decimalValue()).isEqualByComparingTo("10500");
        assertThat(invoice.path("paymentStatus").asText()).isEqualTo("PARTIALLY_PAID");
        assertThat(invoice.path("attachmentIds").size()).isEqualTo(2);
        assertThat(data(call(get(root(orderId) + "/invoice"), "buyer", 200))).isEqualTo(invoice);
        call(post(root(orderId) + "/complete-sale").content(json.writeValueAsString(request)), "seller", 200);
        verify(control, times(1)).complete(eq(orderId), any(), anyString());

        var account = data(call(get("/internal/orders/customers/5/account").param("companyId", "1"), "seller", 200));
        assertThat(account.path("soldByCurrency").path("UZS").decimalValue()).isEqualByComparingTo("15000");
        assertThat(account.path("paidByCurrency").path("UZS").decimalValue()).isEqualByComparingTo("4500");
        assertThat(account.path("remainingByCurrency").path("UZS").decimalValue()).isEqualByComparingTo("10500");
        assertThat(account.path("orders").size()).isEqualTo(1);
        call(get("/internal/orders/customers/5/account").param("companyId", "1"), "stranger", 403);
        var debts = data(call(get("/internal/orders/customer-debts").param("companyId", "1"), "seller", 200));
        assertThat(debts.path("costumers").get(0).path("amountByCurrency").path("UZS").decimalValue())
                .isEqualByComparingTo("10500");

        request.put("prepaymentValue", 40);
        call(post(root(orderId) + "/complete-sale").content(json.writeValueAsString(request)), "seller", 409);
    }

    @Test
    void prepaymentNeedsReceiptAndCannotExceedSaleTotal() throws Exception {
        long orderId = create("prepayment-invalid", "2");
        when(saleCustomers.get(5L, "Bearer seller")).thenReturn(new SaleCustomerClient.Envelope(true,
                new SaleCustomerClient.Customer(5L, 1L, "Buyer", "123", "CONTRACT-1", 30)));
        var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(salePayload("invalid-prepayment"));
        request.put("paymentMethod", "CREDIT");
        request.put("customerId", 5);
        request.put("prepaymentType", "AMOUNT");
        request.put("prepaymentValue", 5000);
        call(post(root(orderId) + "/complete-sale").content(json.writeValueAsString(request)), "seller", 400);
        when(saleFiles.info("receipt.pdf", "Bearer seller"))
                .thenReturn(new SaleFileClient.Info("receipt.pdf", 100L, "application/pdf"));
        request.put("attachmentId", "receipt.pdf");
        request.put("prepaymentValue", 15001);
        call(post(root(orderId) + "/complete-sale").content(json.writeValueAsString(request)), "seller", 400);
        request.put("prepaymentType", "PERCENT");
        request.put("prepaymentValue", 101);
        call(post(root(orderId) + "/complete-sale").content(json.writeValueAsString(request)), "seller", 400);
        request.put("prepaymentType", "AMOUNT");
        request.put("prepaymentValue", 5000);
        when(saleFiles.info("receipt.pdf", "Bearer seller"))
                .thenReturn(new SaleFileClient.Info("receipt.pdf", 4L * 1024 * 1024, "application/pdf"));
        call(post(root(orderId) + "/complete-sale").content(json.writeValueAsString(request)), "seller", 400);
        verify(control, never()).complete(eq(orderId), any(), anyString());
    }

    @Test
    void fullAmountPrepaymentAcceptsLegacySingleReceiptAndLeavesNoDebt() throws Exception {
        long orderId = create("full-prepayment-order", "2");
        when(saleCustomers.get(5L, "Bearer seller")).thenReturn(new SaleCustomerClient.Envelope(true,
                new SaleCustomerClient.Customer(5L, 1L, "Buyer", "123", "CONTRACT-1", 30)));
        when(saleFiles.info("receipt.pdf", "Bearer seller"))
                .thenReturn(new SaleFileClient.Info("receipt.pdf", 100L, "application/pdf"));
        when(control.complete(eq(orderId), any(), anyString())).thenAnswer(call -> {
            remoteStates.put(orderId, "COMMITTED");
            return reservation(orderId);
        });
        var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(salePayload("full-prepayment"));
        request.put("paymentMethod", "CREDIT");
        request.put("customerId", 5);
        request.put("prepaymentType", "AMOUNT");
        request.put("prepaymentValue", 15000);
        request.put("attachmentId", "receipt.pdf");

        var invoice = data(call(post(root(orderId) + "/complete-sale")
                .content(json.writeValueAsString(request)), "seller", 200));

        assertThat(invoice.path("paymentStatus").asText()).isEqualTo("PAID");
        assertThat(invoice.path("remainingAmount").decimalValue()).isEqualByComparingTo("0");
        assertThat(invoice.path("attachmentIds").get(0).asText()).isEqualTo("receipt.pdf");
        var debts = data(call(get("/internal/orders/customer-debts").param("companyId", "1"), "seller", 200));
        assertThat(debts.path("costumers").size()).isZero();
    }

    @Test
    void percentagePrepaymentPreservesFractionalSaleAmounts() throws Exception {
        long orderId = create("fractional-prepayment", "2");
        when(saleCustomers.get(5L, "Bearer seller")).thenReturn(new SaleCustomerClient.Envelope(true,
                new SaleCustomerClient.Customer(5L, 1L, "Buyer", "123", "CONTRACT-1", 30)));
        when(saleFiles.info("receipt.pdf", "Bearer seller"))
                .thenReturn(new SaleFileClient.Info("receipt.pdf", 100L, "application/pdf"));
        when(control.complete(eq(orderId), any(), anyString())).thenAnswer(call -> {
            remoteStates.put(orderId, "COMMITTED");
            return reservation(orderId);
        });
        var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(salePayload("fractional-sale"));
        request.put("paymentMethod", "CREDIT");
        request.put("customerId", 5);
        request.put("prepaymentType", "PERCENT");
        request.put("prepaymentValue", 100);
        request.putArray("attachmentIds").add("receipt.pdf");
        var item = (com.fasterxml.jackson.databind.node.ObjectNode) request.path("items").get(0);
        item.put("quantity", new BigDecimal("0.001"));
        item.put("unitPrice", new BigDecimal("0.001"));

        var invoice = data(call(post(root(orderId) + "/complete-sale")
                .content(json.writeValueAsString(request)), "seller", 200));

        assertThat(invoice.path("paidAmount").decimalValue()).isEqualByComparingTo("0.000001");
        assertThat(invoice.path("remainingAmount").decimalValue()).isEqualByComparingTo("0");
    }

    @Test
    void invoiceShowsTwentyPercentPrepaymentAfterDiscountVatAndDelivery() throws Exception {
        long orderId = create("twenty-percent-invoice", "100");
        when(saleCustomers.get(5L, "Bearer seller")).thenReturn(new SaleCustomerClient.Envelope(true,
                new SaleCustomerClient.Customer(5L, 1L, "Buyer", "123", "CONTRACT-1", 30)));
        when(saleFiles.info("receipt.pdf", "Bearer seller"))
                .thenReturn(new SaleFileClient.Info("receipt.pdf", 100L, "application/pdf"));
        when(control.complete(eq(orderId), any(), anyString())).thenAnswer(call -> {
            remoteStates.put(orderId, "COMMITTED");
            return reservation(orderId);
        });
        var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(salePayload("twenty-percent-sale"));
        request.put("paymentMethod", "CREDIT");
        request.put("customerId", 5);
        request.put("prepaymentType", "PERCENT");
        request.put("prepaymentValue", 20);
        request.putArray("attachmentIds").add("receipt.pdf");
        request.put("deliveryMethod", "DELIVERY");
        request.put("buyerPhone", "+998901234567");
        request.put("deliveryAddress", "Toshkent");
        request.put("deliveryPriceMode", "EXTRA");
        request.put("deliveryAmount", 30000);
        request.put("vatMode", "INCLUDED");
        request.put("vatRate", 12);
        var item = (com.fasterxml.jackson.databind.node.ObjectNode) request.path("items").get(0);
        item.put("quantity", 100);
        item.put("unitPrice", 1000);
        item.put("discountPercent", 5);

        var invoice = data(call(post(root(orderId) + "/complete-sale")
                .content(json.writeValueAsString(request)), "seller", 200));

        assertThat(invoice.path("totalAmount").decimalValue()).isEqualByComparingTo("125000");
        assertThat(invoice.path("paidAmount").decimalValue()).isEqualByComparingTo("25000");
        assertThat(invoice.path("remainingAmount").decimalValue()).isEqualByComparingTo("100000");
        assertThat(invoice.path("paymentStatus").asText()).isEqualTo("PARTIALLY_PAID");
        var history = data(call(get(root(orderId) + "/payments"), "seller", 200));
        assertThat(history.path("payments").get(0).path("amount").decimalValue()).isEqualByComparingTo("25000");
    }

    @Test
    void laterPaymentsUpdateHistoryInvoiceAndCustomerDebtWithoutDuplicates() throws Exception {
        long orderId = creditInvoiceWithPrepayment();
        String path = root(orderId) + "/payments";
        var before = data(call(get(path), "seller", 200));
        assertThat(before.path("paidAmount").decimalValue()).isEqualByComparingTo("3000");
        assertThat(before.path("payments").get(0).path("type").asText()).isEqualTo("PREPAYMENT");
        String payment = paymentPayload("later-one", "5000");

        var partial = data(call(post(path).content(payment), "seller", 200));

        assertThat(partial.path("paidAmount").decimalValue()).isEqualByComparingTo("8000");
        assertThat(partial.path("remainingAmount").decimalValue()).isEqualByComparingTo("7000");
        assertThat(partial.path("payments").size()).isEqualTo(2);
        call(post(path).content(payment), "seller", 200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM order_payments", Long.class)).isEqualTo(1L);
        var account = data(call(get("/internal/orders/customers/5/account").param("companyId", "1"), "seller", 200));
        assertThat(account.path("paidByCurrency").path("UZS").decimalValue()).isEqualByComparingTo("8000");
        assertThat(account.path("remainingByCurrency").path("UZS").decimalValue()).isEqualByComparingTo("7000");
        var closed = data(call(post(path).content(paymentPayload("later-two", "7000")), "seller", 200));
        assertThat(closed.path("paymentStatus").asText()).isEqualTo("PAID");
        assertThat(closed.path("remainingAmount").decimalValue()).isEqualByComparingTo("0");
        assertThat(closed.path("payments").size()).isEqualTo(3);
        assertThat(data(call(get(root(orderId) + "/invoice"), "buyer", 200)).path("paidAmount").decimalValue())
                .isEqualByComparingTo("15000");
        var debts = data(call(get("/internal/orders/customer-debts").param("companyId", "1"), "seller", 200));
        assertThat(debts.path("costumers").size()).isZero();
        call(post(path).content(payment), "seller", 200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM order_payments", Long.class)).isEqualTo(2L);
    }

    @Test
    void paymentValidationRejectsOverpaymentChangedRetriesAndForeignSellers() throws Exception {
        long orderId = creditInvoiceWithPrepayment();
        String path = root(orderId) + "/payments";
        call(post(path).content(paymentPayload("invalid", "12001")), "seller", 409);
        call(post(path).content(paymentPayload("invalid", "0")), "seller", 400);
        call(post(path).content(paymentPayload("invalid", "100").replace("CASH", "CREDIT")), "seller", 400);
        call(post(path).content(paymentPayload("invalid", "100").replace("[\"receipt.pdf\"]", "[]")), "seller", 400);
        call(post(path).content(paymentPayload("invalid", "100")), "stranger", 403);
        call(post(path).content(paymentPayload("invalid", "100")), "buyer", 403);
        call(get(path), "other", 403);
        call(post(path).content(paymentPayload("valid-key", "100")), "seller", 200);
        call(post(path).content(paymentPayload("valid-key", "200")), "seller", 409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM order_payments", Long.class)).isEqualTo(1L);
        when(saleFiles.info("receipt.pdf", "Bearer seller"))
                .thenReturn(new SaleFileClient.Info("receipt.pdf", 2097153L, "application/pdf"));
        call(post(path).content(paymentPayload("oversized", "100")), "seller", 400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM order_payments", Long.class)).isEqualTo(1L);
    }

    @Test
    void concurrentPaymentsCannotOverpayTheSameOrder() throws Exception {
        long orderId = creditInvoiceWithPrepayment();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Callable<Integer> first = () -> {
                start.await();
                return mvc.perform(post(root(orderId) + "/payments").header("Authorization", "Bearer seller")
                        .contentType("application/json").content(paymentPayload("race-one", "8000")))
                        .andReturn().getResponse().getStatus();
            };
            Callable<Integer> second = () -> {
                start.await();
                return mvc.perform(post(root(orderId) + "/payments").header("Authorization", "Bearer seller")
                        .contentType("application/json").content(paymentPayload("race-two", "8000")))
                        .andReturn().getResponse().getStatus();
            };
            Future<Integer> a = pool.submit(first);
            Future<Integer> b = pool.submit(second);
            start.countDown();
            assertThat(List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM order_payments", Long.class)).isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void buyerReceiptIsPrivateAndOnlySellerApprovalReducesDebt() throws Exception {
        long id = creditInvoiceWithPrepayment();
        String path = root(id) + "/payment-claims";
        var file = new org.springframework.mock.web.MockMultipartFile("files", "receipt.pdf", "application/pdf",
                "%PDF-1.7 receipt".getBytes(StandardCharsets.UTF_8));
        java.util.function.Supplier<MockHttpServletRequestBuilder> request = () -> multipart(path)
                .file(file).param("idempotencyKey", "claim-1").param("amount", "5000").param("paymentMethod", "TRANSFER")
                .param("paymentDate", "2026-11-01").param("operationNumber", "TR-33");
        call(request.get(), "other", 403);
        var pending = data(call(request.get(), "buyer", 200));
        assertThat(pending.path("remainingAmount").decimalValue()).isEqualByComparingTo("12000");
        var claim = pending.path("payments").get(1);
        assertThat(claim.path("type").asText()).isEqualTo("PENDING");
        assertThat(claim.path("receiptCount").asInt()).isEqualTo(1);
        assertThat(claim.path("paymentDate").asText()).isEqualTo("2026-11-01");
        assertThat(claim.path("operationNumber").asText()).isEqualTo("TR-33");
        String queue = "/api/v1/orders/payment-claims/pending?companyId=1";
        call(get(queue), "buyer", 403);
        call(get(queue), "stranger", 403);
        assertThat(data(call(get(queue), "seller", 200)).get(0).path("orderId").asLong()).isEqualTo(id);
        call(request.get(), "buyer", 200);
        assertThat(data(call(get("/api/v1/orders/my-debts"), "other", 200)).size()).isZero();
        assertThat(data(call(get("/api/v1/orders/my-debts"), "buyer", 200)).get(0)
                .path("remainingAmount").decimalValue()).isEqualByComparingTo("12000");
        String entry = path + "/" + claim.path("id").asLong();
        call(get(entry + "/receipts/0"), "other", 403);
        call(get(entry + "/receipts/0"), "stranger", 403);
        assertThat(call(get(entry + "/receipts/0"), "seller", 200).getResponse().getContentAsByteArray())
                .isEqualTo(file.getBytes());
        call(post(entry + "/review").content("{\"approved\":true}"), "buyer", 403);
        call(post(entry + "/review").content("{\"approved\":true}"), "stranger", 403);
        call(post(entry + "/review").content("{\"approved\":true}"), "seller", 200);
        var paid = data(call(post(entry + "/review").content("{\"approved\":true}"), "seller", 200));
        assertThat(paid.path("remainingAmount").decimalValue()).isEqualByComparingTo("7000");
        assertThat(data(call(get(queue), "seller", 200)).size()).isZero();
        call(post(entry + "/review").content("{\"approved\":false,\"rejectionReason\":\"Mismatch\"}"), "seller", 409);
        var next = multipart(path).file(file).param("idempotencyKey", "claim-2")
                .param("amount", "1000").param("paymentMethod", "CASH");
        var second = data(call(next, "buyer", 200)).path("payments").get(2);
        String review = path + "/" + second.path("id").asLong() + "/review";
        call(post(review).content("{\"approved\":false}"), "seller", 400);
        call(post(review).content("{\"approved\":true,\"checked\":false}"), "seller", 400);
        call(post(review).content("{\"approved\":false,\"checked\":true,\"rejectionReason\":\"Mismatch\"}"), "seller", 200);
        var debt = data(call(get("/api/v1/orders/my-debts"), "buyer", 200)).get(0);
        assertThat(debt.path("remainingAmount").decimalValue()).isEqualByComparingTo("7000");
        assertThat(debt.path("payments").get(2).path("rejectionReason").asText()).isEqualTo("Mismatch");
    }

    private long creditInvoiceWithPrepayment() throws Exception {
        long orderId = create("payment-history-order", "2");
        when(saleCustomers.get(5L, "Bearer seller")).thenReturn(new SaleCustomerClient.Envelope(true,
                new SaleCustomerClient.Customer(5L, 1L, "Buyer", "123", "CONTRACT-1", 30)));
        when(saleFiles.info("receipt.pdf", "Bearer seller"))
                .thenReturn(new SaleFileClient.Info("receipt.pdf", 100L, "application/pdf"));
        when(control.complete(eq(orderId), any(), anyString())).thenAnswer(call -> {
            remoteStates.put(orderId, "COMMITTED");
            return reservation(orderId);
        });
        var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(salePayload("sale-with-history"));
        request.put("paymentMethod", "CREDIT");
        request.put("customerId", 5);
        request.put("prepaymentType", "AMOUNT");
        request.put("prepaymentValue", 3000);
        request.putArray("attachmentIds").add("receipt.pdf");
        call(post(root(orderId) + "/complete-sale").content(json.writeValueAsString(request)), "seller", 200);
        return orderId;
    }

    private String paymentPayload(String key, String amount) {
        return "{\"idempotencyKey\":\"" + key + "\",\"amount\":" + amount
                + ",\"paymentMethod\":\"CASH\",\"attachmentIds\":[\"receipt.pdf\"]}";
    }

    @Test void contractCreditStoresDueDateAndDefiniteStockFailureAllowsANewAttempt() throws Exception {
        long id=create("credit-success","2");
        when(saleCustomers.get(5L,"Bearer seller")).thenReturn(new SaleCustomerClient.Envelope(true,
                new SaleCustomerClient.Customer(5L,1L,"Buyer","123","CONTRACT-1",30)));
        when(control.complete(eq(id),any(), anyString())).thenThrow(failure(409));
        String request=salePayload("first-attempt").replace("CASH","CREDIT").replace("\"buyerName\"","\"customerId\":5,\"buyerName\"");
        call(post(root(id)+"/complete-sale").content(request),"seller",409);
        assertThat(orders.findById(id).orElseThrow().getStatus()).isEqualTo(OrderStatus.RESERVED);
        when(control.complete(eq(id),any(), anyString())).thenAnswer(c -> {remoteStates.put(id,"COMMITTED");return reservation(id);});
        call(post(root(id)+"/complete-sale").content(request),"seller",409);
        var invoice=data(call(post(root(id)+"/complete-sale").content(request.replace("first-attempt","second-attempt")),"seller",200));
        assertThat(invoice.path("contractNumber").asText()).isEqualTo("CONTRACT-1");
        assertThat(invoice.path("paymentStatus").asText()).isEqualTo("UNPAID");
        assertThat(invoice.path("paymentDueDate").asText()).isEqualTo("2026-12-02");
    }

    @Test void sellerAcceptsLeadForActualBuyerAndCannotIncreaseRequestedQuantity() throws Exception {
        when(leadWorkflow.lead(11L,"Bearer seller")).thenReturn(new SellerWorkflowClient.LeadEnvelope(true,
                new SellerWorkflowClient.Lead(11L,7L,42L,1L,"NEW","Buyer","123",null,"Lead note",
                        List.of(new SellerWorkflowClient.Item(100L,BigDecimal.TEN,"Steel",BigDecimal.TEN)))));
        String request="{\"idempotencyKey\":\"accept-11\",\"buyerAgreementConfirmed\":true,\"items\":[{\"productId\":100,\"quantity\":2}]}";
        var response=data(call(post("/internal/orders/leads/11/accept").content(request),"seller",200));
        assertThat(response.path("buyerId").asLong()).isEqualTo(7L);
        assertThat(response.path("orderNumber").asText()).isEqualTo("RQ-11");
        long orderId = response.path("id").asLong();
        String statusRequest = "[" + orderId + "]";
        assertThat(data(call(post("/internal/orders/lead-statuses").content(statusRequest), "buyer", 200))
                .path(Long.toString(orderId)).asText()).isEqualTo("RESERVED");
        call(post("/internal/orders/lead-statuses").content(statusRequest), "other", 403);
        assertThat(data(call(get(root(orderId)), "buyer", 200)).path("orderNumber").asText()).isEqualTo("RQ-11");
        assertThat(data(call(get(root(orderId)), "seller", 200)).path("orderNumber").asText()).isEqualTo("RQ-11");
        call(post("/internal/orders/leads/11/accept").content(request),"seller",200);
        assertThat(orders.count()).isEqualTo(1);
        call(post("/internal/orders/leads/11/accept").content(request.replace("quantity\":2","quantity\":11")),"seller",409);
        call(post("/internal/orders/leads/11/accept").content(request.replace("Confirmed\":true","Confirmed\":false")),"seller",409);
        var saved=orders.findByLeadId(11L).orElseThrow(); saved.setStatus(OrderStatus.SHIPPED); orders.saveAndFlush(saved);
        assertThat(data(call(post("/internal/orders/lead-statuses").content(statusRequest), "seller", 200))
                .path(Long.toString(orderId)).asText()).isEqualTo("SHIPPED");
        call(post("/internal/orders/leads/11/accept").content(request),"seller",200);
    }

    @Test void pressMinimumRejectsOneUnitBeforeReservationAndAcceptsFiftyWithoutIncreasingOriginalLead() throws Exception {
        when(products.get(60L)).thenReturn(new ProductClient.ProductSnapshot(60L, 1L, 42L, "press",
                new BigDecimal("14000"), "UZS", 50L, true));
        when(leadWorkflow.lead(60L, "Bearer seller")).thenReturn(new SellerWorkflowClient.LeadEnvelope(true,
                new SellerWorkflowClient.Lead(60L, 7L, 42L, 1L, "NEW", "Buyer", "123", null, null,
                        List.of(new SellerWorkflowClient.Item(60L, BigDecimal.ONE, "press", new BigDecimal("14000"))))));
        String body = "{\"idempotencyKey\":\"press-accept\",\"buyerAgreementConfirmed\":false,\"items\":[{\"productId\":60,\"quantity\":1.000}]}";
        var rejected = call(post("/internal/orders/leads/60/accept").content(body), "seller", 400);
        assertThat(json.readTree(rejected.getResponse().getContentAsString()).path("message").asText())
                .isEqualTo("Mahsulot uchun minimal buyurtma miqdori: 50. Kamida shu miqdorni kiriting.");
        assertThat(orders.count()).isZero();
        verifyNoInteractions(control);
        // Existing one-unit leads cannot be silently inflated to the minimum.
        call(post("/internal/orders/leads/60/accept").content(body.replace("1.000", "50")), "seller", 409);

        when(leadWorkflow.lead(61L, "Bearer seller")).thenReturn(new SellerWorkflowClient.LeadEnvelope(true,
                new SellerWorkflowClient.Lead(61L, 7L, 42L, 1L, "NEW", "Buyer", "123", null, null,
                        List.of(new SellerWorkflowClient.Item(60L, new BigDecimal("50"), "press", new BigDecimal("14000"))))));
        var accepted = data(call(post("/internal/orders/leads/61/accept").content(body.replace("1.000", "50.000")), "seller", 200));
        assertThat(accepted.path("buyerId").asLong()).isEqualTo(7L);
        assertThat(accepted.path("status").asText()).isEqualTo("RESERVED");
        verify(control).reserve(anyLong(), argThat(request -> request.buyerId().equals(7L)
                && request.items().size() == 1 && request.items().getFirst().productId().equals(60L)
                && request.items().getFirst().quantity().compareTo(new BigDecimal("50")) == 0), eq("UZ"));
    }

    @Test void vatAndDeliveryTotalsAreSavedAndRetriesKeepTheSameInvoice() throws Exception {
        // 1400 - 20% = 1120. INCLUDED 12% ichidagi QQS = 120.
        for (String vatMode : List.of("NONE", "INCLUDED", "EXCLUDED")) {
            for (String shippingMode : List.of("INCLUDED", "EXCLUDED", "IN_PRICE")) {
                String key = "vat-" + vatMode + "-" + shippingMode;
                long id = create(key, "2");
                when(control.complete(eq(id), any(), anyString())).thenAnswer(c -> {
                    remoteStates.put(id, "COMMITTED");
                    return reservation(id);
                });
                var payload = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(salePayload(key));
                payload.put("deliveryMethod", "DELIVERY");
                payload.put("buyerPhone", "+998901234567");
                payload.put("deliveryAddress", "Toshkent");
                payload.put("vehicleNumber", "01 A 123 BC");
                payload.put("vatMode", vatMode);
                payload.put("vatRate", 12);
                if (vatMode.equals("NONE")) payload.put("vatRate", 0);
                payload.put("deliveryPriceMode", "EXTRA");
                payload.put("deliveryAmount", 112);
                payload.put("deliveryVatMode", shippingMode);
                payload.put("deliveryVatRate", 12);
                if (shippingMode.equals("IN_PRICE")) {
                    payload.put("deliveryPriceMode", "INCLUDED");
                    payload.remove("deliveryVatMode");
                    payload.remove("deliveryVatRate");
                }
                var item = (com.fasterxml.jackson.databind.node.ObjectNode) payload.path("items").get(0);
                item.put("unitPrice", 1400);
                item.put("discountPercent", 20);
                BigDecimal expectedVat = BigDecimal.ZERO;
                BigDecimal expectedTotal = new BigDecimal("1120");
                if (vatMode.equals("INCLUDED")) expectedVat = new BigDecimal("120");
                if (vatMode.equals("EXCLUDED")) {
                    expectedVat = new BigDecimal("134.4");
                    expectedTotal = new BigDecimal("1254.4");
                }
                BigDecimal shippingVat = BigDecimal.ZERO;
                if (shippingMode.equals("INCLUDED")) {
                    shippingVat = new BigDecimal("12");
                    expectedTotal = expectedTotal.add(new BigDecimal("112"));
                }
                if (shippingMode.equals("EXCLUDED")) {
                    shippingVat = new BigDecimal("13.44");
                    expectedTotal = expectedTotal.add(new BigDecimal("125.44"));
                }
                expectedVat = expectedVat.add(shippingVat);
                String body = json.writeValueAsString(payload);
                var invoice = data(call(post(root(id) + "/complete-sale").content(body), "seller", 200));
                assertThat(invoice.path("subtotalAmount").decimalValue()).isEqualByComparingTo("1400");
                assertThat(invoice.path("discountTotalAmount").decimalValue()).isEqualByComparingTo("280");
                assertThat(invoice.path("totalAmount").decimalValue()).isEqualByComparingTo(expectedTotal);
                assertThat(invoice.path("vatAmount").decimalValue()).isEqualByComparingTo(expectedVat);
                assertThat(invoice.path("deliveryVatAmount").decimalValue()).isEqualByComparingTo(shippingVat);
                assertThat(invoice.path("amountWithoutVat").decimalValue())
                        .isEqualByComparingTo(expectedTotal.subtract(expectedVat));
                assertThat(invoice.path("vehicleNumber").asText()).isEqualTo("01 A 123 BC");
                assertThat(data(call(get(root(id) + "/invoice"), "buyer", 200))).isEqualTo(invoice);
                assertThat(data(call(get(root(id)), "buyer", 200)).path("totalAmount").decimalValue())
                        .isEqualByComparingTo(expectedTotal);
                payload.put("deliveryAmount", new BigDecimal("112.000"));
                call(post(root(id) + "/complete-sale").content(json.writeValueAsString(payload)), "seller", 200);
                // Bir xil key bilan summa, stavka yoki mashina raqamini o'zgartirib bo'lmaydi.
                for (String field : List.of("deliveryAmount", "vatRate", "deliveryVatRate", "vehicleNumber")) {
                    var changed = payload.deepCopy();
                    if (field.equals("vehicleNumber")) changed.put(field, "01 B 456 CD");
                    else if (field.equals("deliveryAmount")) changed.put(field, 113);
                    else changed.put(field, 0);
                    if (field.equals("vatRate") && vatMode.equals("NONE")) continue;
                    if (field.equals("deliveryVatRate") && shippingMode.equals("IN_PRICE")) continue;
                    call(post(root(id) + "/complete-sale").content(json.writeValueAsString(changed)), "seller", 409);
                }
                verify(control, times(1)).complete(eq(id), any(), anyString());
            }
        }
    }

    @Test void oldInvoiceWithoutVatAndDeliveryFieldsStillOpensWithoutRecalculation() throws Exception {
        long id = create("legacy-invoice", "2");
        when(control.complete(eq(id), any(), anyString())).thenAnswer(c -> {
            remoteStates.put(id, "COMMITTED");
            return reservation(id);
        });
        call(post(root(id) + "/complete-sale").content(salePayload("legacy-key")), "seller", 200);
        String saved = jdbc.queryForObject("SELECT payload FROM order_invoices WHERE order_id = ?", String.class, id);
        var legacy = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(saved);
        legacy.remove(List.of("vatMode", "vatRate", "deliveryPriceMode", "deliveryAmount",
                "deliveryVatMode", "deliveryVatRate", "vehicleNumber", "subtotalAmount",
                "discountTotalAmount", "vatAmount", "deliveryVatAmount", "amountWithoutVat"));
        jdbc.update("UPDATE order_invoices SET payload = ? WHERE order_id = ?", json.writeValueAsString(legacy), id);
        var invoice = data(call(get(root(id) + "/invoice"), "buyer", 200));
        assertThat(invoice.path("totalAmount").decimalValue()).isEqualByComparingTo("15000");
        assertThat(invoice.path("vatAmount").isNull()).isTrue();
        assertThat(data(call(post(root(id) + "/complete-sale").content(salePayload("legacy-key")), "seller", 200)))
                .isEqualTo(invoice);
        verify(control, times(1)).complete(eq(id), any(), anyString());
    }

    @Test void invalidVatAndDeliverySettingsAreRejectedBeforeStockIsCommitted() throws Exception {
        long id = create("invalid-vat", "2");
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(salePayload("invalid-vat"));
        for (String settings : List.of(
                "{\"vatMode\":\"EXCLUDED\"}",
                "{\"vatMode\":\"NONE\",\"vatRate\":12}",
                "{\"vatRate\":12}",
                "{\"vatMode\":\"INCLUDED\",\"vatRate\":101}",
                "{\"deliveryAmount\":100}")) {
            var invalid = payload.deepCopy();
            invalid.setAll((com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(settings));
            call(post(root(id) + "/complete-sale").content(json.writeValueAsString(invalid)), "seller", 400);
        }
        payload.put("deliveryMethod", "DELIVERY");
        payload.put("buyerPhone", "123");
        payload.put("deliveryAddress", "Toshkent");
        for (String settings : List.of(
                "{\"deliveryPriceMode\":\"EXTRA\"}",
                "{\"deliveryAmount\":100}",
                "{\"deliveryPriceMode\":\"EXTRA\",\"deliveryAmount\":-1}",
                "{\"deliveryPriceMode\":\"INCLUDED\",\"deliveryVatMode\":\"EXCLUDED\",\"deliveryVatRate\":12}")) {
            var invalid = payload.deepCopy();
            invalid.setAll((com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(settings));
            call(post(root(id) + "/complete-sale").content(json.writeValueAsString(invalid)), "seller", 400);
        }
        verify(control, never()).complete(eq(id), any(), anyString());
    }

    @Test
    void oldReservationVatIsNotAppliedWhenSaleOmitsVat() throws Exception {
        var savedTerms = json.readValue("""
                {"deliveryMethod":"DELIVERY","buyerPhone":"+998901234567",
                 "deliveryAddress":"Toshkent","vatMode":"EXCLUDED","vatRate":12,
                 "deliveryPriceMode":"EXTRA","deliveryAmount":200000,
                 "deliveryVatMode":"EXCLUDED","deliveryVatRate":12}
                """, org.example.dto.order.SaleTerms.class);
        String payload = salePayload("legacy-reservation-vat")
                .replace(",\"deliveryMethod\":\"PICKUP\"", "");
        var sale = json.readValue(payload, org.example.dto.order.SaleRequest.class);

        var merged = org.example.mapper.SaleTermsMapper.merge(sale, new Order(), savedTerms);

        assertThat(merged.vatMode()).isNull();
        assertThat(merged.vatRate()).isNull();
        assertThat(merged.deliveryVatMode()).isNull();
        assertThat(merged.deliveryVatRate()).isNull();
        assertThat(merged.deliveryAddress()).isEqualTo("Toshkent");
        assertThat(merged.deliveryAmount()).isEqualByComparingTo("200000");
    }

    @Test void reservedTermsSurviveReloadAndAreUsedBySaleAndInvoice() throws Exception {
        when(leadWorkflow.lead(91L,"Bearer seller")).thenReturn(new SellerWorkflowClient.LeadEnvelope(true,
                new SellerWorkflowClient.Lead(91L,7L,42L,1L,"NEW","Buyer","123",null,"Note",
                        List.of(new SellerWorkflowClient.Item(100L,BigDecimal.TEN,"Steel",BigDecimal.TEN)))));
        String accept = """
                {"idempotencyKey":"accept-91","buyerAgreementConfirmed":true,
                 "items":[{"productId":100,"quantity":2}],
                 "saleTerms":{"deliveryMethod":"DELIVERY","buyerPhone":"+998901234567",
                   "deliveryAddress":"Toshkent","vehicleNumber":"01 A 123 BC",
                   "vatMode":"EXCLUDED","vatRate":12,"deliveryPriceMode":"EXTRA",
                   "deliveryAmount":200000,"deliveryVatMode":"INCLUDED","deliveryVatRate":12}}
                """;
        var accepted = data(call(post("/internal/orders/leads/91/accept").content(accept),"seller",200));
        long id = accepted.path("id").asLong();
        when(control.availability(id,1L,"UZ")).thenReturn(List.of(
                new ControlClient.Availability(100L,new BigDecimal("2"),new BigDecimal("5"),new BigDecimal("7"))));
        assertThat(accepted.path("totalAmount").decimalValue()).isEqualByComparingTo("225000.250");
        assertThat(accepted.path("saleTerms").path("vatMode").isNull()).isTrue();
        assertThat(accepted.path("saleTerms").path("deliveryVatMode").isNull()).isTrue();
        assertThat(data(call(get(root(id)),"seller",200)).path("saleTerms")).isEqualTo(accepted.path("saleTerms"));
        assertThat(data(call(get(root(id)+"/checkout"),"seller",200)).path("order").path("saleTerms"))
                .isEqualTo(accepted.path("saleTerms"));
        call(post("/internal/orders/leads/91/accept").content(accept.replace("200000", "200000.000")),"seller",200);
        call(post("/internal/orders/leads/91/accept").content(accept.replace("200000", "200001")),"seller",409);
        when(companies.summary(1L)).thenReturn(new CompanyClient.Summary(1L, "Seller", "123456789", "https://media.example.com/seller.png"));
        when(control.complete(eq(id),any(),anyString())).thenAnswer(c -> {remoteStates.put(id,"COMMITTED");return reservation(id);});
        String sale = salePayload("reserved-sale").replace(",\"deliveryMethod\":\"PICKUP\"", "");
        var saleWithVat = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(sale);
        saleWithVat.put("vatMode", "EXCLUDED");
        saleWithVat.put("vatRate", 12);
        saleWithVat.put("deliveryPriceMode", "EXTRA");
        saleWithVat.put("deliveryAmount", 200000);
        saleWithVat.put("deliveryVatMode", "INCLUDED");
        saleWithVat.put("deliveryVatRate", 12);
        sale = json.writeValueAsString(saleWithVat);
        var invoice = data(call(post(root(id)+"/complete-sale").content(sale),"seller",200));
        assertThat(invoice.path("totalAmount").decimalValue()).isEqualByComparingTo("216800");
        assertThat(invoice.path("sellerStir").asText()).isEqualTo("123456789");
        assertThat(invoice.path("orderNumber").asText()).isEqualTo("RQ-91");
        assertThat(invoice.path("sellerLogoUrl").asText()).isEqualTo("https://media.example.com/seller.png");
        assertThat(invoice.path("vehicleNumber").asText()).isEqualTo("01 A 123 BC");
        assertThat(invoice.path("vatMode").asText()).isEqualTo("EXCLUDED");
        assertThat(invoice.path("deliveryAmount").decimalValue()).isEqualByComparingTo("200000");
        call(post(root(id)+"/complete-sale").content(sale),"seller",200);
        when(companies.summary(1L)).thenReturn(new CompanyClient.Summary(1L,"Changed","999999999"));
        assertThat(data(call(get(root(id)+"/invoice"),"buyer",200))).isEqualTo(invoice);
        call(post("/internal/orders/leads/91/accept").content(accept),"seller",200);
        verify(control,times(1)).complete(eq(id),any(),anyString());
    }

    @Test void companyBuyerTaxIdentityIsCheckedWithoutBuyerTypeAndFrozen() throws Exception {
        long id = create("buyer-tax", "2");
        when(companies.summary(1L)).thenReturn(new CompanyClient.Summary(1L,"Seller","123456789"));
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(salePayload("tax-sale"));
        var identity = payload.putObject("buyerIdentity");
        identity.put("companyId",2);
        when(companies.ownership(2L,7L)).thenReturn(new CompanyClient.Ownership(2L,true,false,true));
        when(companies.summary(2L)).thenReturn(new CompanyClient.Summary(2L,"Buyer company","987654321"));
        call(post(root(id)+"/complete-sale").content(json.writeValueAsString(payload)),"seller",400);
        when(companies.ownership(2L,7L)).thenReturn(new CompanyClient.Ownership(2L,true,true,true));
        when(control.complete(eq(id),any(),anyString())).thenAnswer(c -> {remoteStates.put(id,"COMMITTED");return reservation(id);});
        var invoice = data(call(post(root(id)+"/complete-sale").content(json.writeValueAsString(payload)),"seller",200));
        assertThat(invoice.has("buyerType")).isFalse();
        assertThat(invoice.path("buyerStir").asText()).isEqualTo("987654321");
        assertThat(invoice.path("buyerCompanyId").asLong()).isEqualTo(2);
        identity.put("stir", "111111111");
        call(post(root(id)+"/complete-sale").content(json.writeValueAsString(payload)),"seller",409);
        when(companies.summary(2L)).thenReturn(new CompanyClient.Summary(2L,"Changed","000000000"));
        assertThat(data(call(get(root(id)+"/invoice"),"buyer",200))).isEqualTo(invoice);
    }

    @Test void invalidReservedTermsDoNotCreateOrderOrReserveStock() throws Exception {
        when(leadWorkflow.lead(92L,"Bearer seller")).thenReturn(new SellerWorkflowClient.LeadEnvelope(true,
                new SellerWorkflowClient.Lead(92L,7L,42L,1L,"NEW","Buyer","123",null,null,
                        List.of(new SellerWorkflowClient.Item(100L,BigDecimal.TEN,"Steel",BigDecimal.TEN)))));
        String request = """
                {"idempotencyKey":"invalid-terms","items":[{"productId":100,"quantity":2}],
                 "buyerAgreementConfirmed":true,"saleTerms":{"deliveryMethod":"DELIVERY"}}
                """;
        call(post("/internal/orders/leads/92/accept").content(request),"seller",400);
        assertThat(orders.count()).isZero();
        verifyNoInteractions(control);
    }

    @Test void legacyBuyerTypeIsIgnoredAndOldInvoiceCanBeRetriedWithoutSelectingType() throws Exception {
        long id = create("legacy-buyer-type", "2");
        when(companies.summary(1L)).thenReturn(new CompanyClient.Summary(1L,"Seller","987654321"));
        when(control.complete(eq(id),any(),anyString())).thenAnswer(c -> {
            remoteStates.put(id,"COMMITTED");
            return reservation(id);
        });
        var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(salePayload("legacy-type-key"));
        var identity = request.putObject("buyerIdentity");
        identity.put("type", "COMPANY");
        identity.put("stir", "123456789");
        var invoice = data(call(post(root(id)+"/complete-sale").content(json.writeValueAsString(request)),"seller",200));
        assertThat(invoice.has("buyerType")).isFalse();
        assertThat(invoice.path("buyerStir").asText()).isEqualTo("123456789");

        // Avvalgi versiyadagi canonical JSON. U eski baza hash'ining formatini qayd qiladi.
        String oldRequest = "{\"idempotencyKey\":\"\",\"paymentMethod\":\"CASH\",\"customerId\":null,\"buyerName\":\"Buyer\",\"buyerPhone\":null,\"deliveryMethod\":\"PICKUP\",\"deliveryAddress\":null,\"attachmentId\":null,\"items\":[{\"productId\":100,\"quantity\":1,\"unitPrice\":1.5E+4}],\"buyerIdentity\":{\"type\":\"COMPANY\",\"stir\":\"123456789\",\"companyId\":null}}";
        String oldHash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(oldRequest.getBytes(StandardCharsets.UTF_8)));
        var oldInvoice = ((com.fasterxml.jackson.databind.node.ObjectNode) invoice).deepCopy();
        oldInvoice.put("buyerType", "COMPANY");
        jdbc.update("UPDATE order_invoices SET request_hash = ?, payload = ? WHERE order_id = ?",
                oldHash, json.writeValueAsString(oldInvoice), id);
        identity.remove("type");
        assertThat(data(call(get(root(id)+"/invoice"),"buyer",200))).isEqualTo(invoice);
        assertThat(data(call(post(root(id)+"/complete-sale").content(json.writeValueAsString(request)),"seller",200)))
                .isEqualTo(invoice);
        identity.put("stir", "111111111");
        call(post(root(id)+"/complete-sale").content(json.writeValueAsString(request)),"seller",409);
        verify(control,times(1)).complete(eq(id),any(),anyString());
    }

    private String salePayload(String key) {
        return "{\"idempotencyKey\":\""+key+"\",\"paymentMethod\":\"CASH\",\"buyerName\":\"Buyer\",\"deliveryMethod\":\"PICKUP\",\"items\":[{\"productId\":100,\"quantity\":1,\"unitPrice\":15000}]}";
    }

    private MvcResult call(MockHttpServletRequestBuilder request, String token, int expected) throws Exception {
        if (!(request instanceof org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder)) {
            request.contentType("application/json");
        }
        if(token != null) request.header("Authorization", "Bearer " + token);
        var result = mvc.perform(request).andReturn();
        assertThat(result.getResponse().getStatus()).describedAs(result.getResponse().getContentAsString()).isEqualTo(expected);
        return result;
    }
    private JsonNode data(MvcResult result) throws Exception { return json.readTree(result.getResponse().getContentAsString()).path("data"); }
    private static String root(long id) { return "/api/v1/orders/" + id; }
    private static Jwt token(String text, Long profile, String role) {
        var builder = Jwt.withTokenValue(text).header("alg", "RS256").subject(text).claim("realm_access", Map.of("roles", List.of(role)));
        if(profile != null) builder.claim("profileId", profile); return builder.build();
    }
    private static FeignException failure(int status) {
        return FeignException.errorStatus("test", Response.builder().status(status).reason("test").headers(Map.of())
                .request(Request.create(Request.HttpMethod.GET, "http://test", Map.of(), null, StandardCharsets.UTF_8, null)).build());
    }
}
