package org.example.dto.order;

import jakarta.validation.constraints.*;
import org.springframework.web.multipart.MultipartFile;
import java.math.BigDecimal;
import java.util.List;

public record BuyerPaymentRequest(
        @NotBlank @Size(max = 128) String idempotencyKey,
        @NotNull @Positive @Digits(integer = 32, fraction = 6) BigDecimal amount,
        @NotNull SaleRequest.PaymentMethod paymentMethod,
        @NotEmpty @Size(max = 5) List<MultipartFile> files,
        @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
        java.time.LocalDate paymentDate,
        @Size(max = 100) String operationNumber
) {
    public record Review(@NotNull Boolean approved, @Size(max = 500) String rejectionReason,
                         @AssertTrue Boolean checked) {}
}
