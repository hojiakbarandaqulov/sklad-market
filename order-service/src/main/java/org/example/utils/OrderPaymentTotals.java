package org.example.utils;

import org.example.dto.order.InvoiceResponse;
import org.example.dto.order.SaleRequest;
import java.math.BigDecimal;

// Faktura summasi va rekvizitlari saqlanadi, to'lov holati tarixdan hisoblanadi.
public final class OrderPaymentTotals {
    private OrderPaymentTotals() {}

    public static InvoiceResponse apply(InvoiceResponse invoice, BigDecimal additionalPaid) {
        if (invoice.paymentMethod() != SaleRequest.PaymentMethod.CREDIT || additionalPaid.signum() == 0) {
            return invoice;
        }
        BigDecimal paid = invoice.paidAmount().add(additionalPaid);
        String status = paid.compareTo(invoice.totalAmount()) >= 0 ? "PAID" : "PARTIALLY_PAID";
        return invoice.withPaidAmount(paid).withPaymentStatus(status);
    }
}
