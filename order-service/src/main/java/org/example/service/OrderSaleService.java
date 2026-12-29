package org.example.service;

import org.example.dto.order.CheckoutResponse;
import org.example.dto.order.InvoiceResponse;
import org.example.dto.order.SaleRequest;
import org.example.dto.order.OrderPaymentsResponse;
import org.example.dto.order.OrderPaymentRequest;
import org.example.enums.AppLanguage;

public interface OrderSaleService {
    java.util.List<OrderPaymentsResponse> myDebts(AppLanguage language);
    OrderPaymentsResponse submitPayment(Long orderId, org.example.dto.order.BuyerPaymentRequest request, AppLanguage language);
    java.util.List<OrderPaymentsResponse> pendingReviews(Long companyId, AppLanguage language);
    OrderPaymentsResponse reviewPayment(Long orderId, Long paymentId, org.example.dto.order.BuyerPaymentRequest.Review review, AppLanguage language);
    org.springframework.http.ResponseEntity<byte[]> receipt(Long orderId, Long paymentId, int index, AppLanguage language);

    OrderPaymentsResponse payments(Long orderId, AppLanguage language);
    OrderPaymentsResponse addPayment(Long orderId,
            OrderPaymentRequest request, String authorization, AppLanguage language);
    CheckoutResponse checkout(Long orderId, Long customerId, String authorization, AppLanguage language);

    InvoiceResponse complete(Long orderId, SaleRequest request, String authorization, AppLanguage language);

    InvoiceResponse invoice(Long orderId, AppLanguage language);

    void recover(AppLanguage language);
}
