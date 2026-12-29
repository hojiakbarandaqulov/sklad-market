package org.example.dto.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record OrderPaymentsResponse(
        Long orderId,
        String orderNumber,
        String invoiceNumber,
        String currency,
        Long customerId,
        String buyerName,
        String contractNumber,
        LocalDate paymentDueDate,
        BigDecimal totalAmount,
        BigDecimal paidAmount,
        BigDecimal remainingAmount,
        String paymentStatus,
        List<Payment> payments,
        String companyName
) {
    public record Payment(
            Long id,
            String type,
            BigDecimal amount,
            SaleRequest.PaymentMethod paymentMethod,
            Instant createdAt,
            List<String> attachmentIds,
            int receiptCount,
            LocalDate paymentDate,
            String operationNumber,
            String rejectionReason,
            Instant reviewedAt
    ) {}
}
