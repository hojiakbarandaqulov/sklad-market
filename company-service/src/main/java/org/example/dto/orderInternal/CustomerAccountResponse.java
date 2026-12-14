package org.example.dto.orderInternal;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

// Summalar valyutalar bo'yicha alohida qaytariladi.
public record CustomerAccountResponse(
        Long companyId,
        Long customerId,
        Map<String, BigDecimal> soldByCurrency,
        Map<String, BigDecimal> paidByCurrency,
        Map<String, BigDecimal> remainingByCurrency,
        LocalDate nearestDueDate,
        List<Sale> orders
) {
    public record Sale(
            Long orderId,
            String orderNumber,
            String invoiceNumber,
            String currency,
            Instant issuedAt,
            BigDecimal totalAmount,
            BigDecimal paidAmount,
            BigDecimal remainingAmount,
            LocalDate paymentDueDate,
            String paymentStatus,
            List<String> attachmentIds,
            List<Product> items
    ) {}
    public record Product(Long productId, String productName, BigDecimal quantity) {}
}
