package org.example.dto.order;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;

public record OrderPaymentRequest(
        @NotBlank @Size(max = 128) String idempotencyKey,
        @NotNull @Positive @Digits(integer = 32, fraction = 6) BigDecimal amount,
        @NotNull SaleRequest.PaymentMethod paymentMethod,
        @NotEmpty @Size(max = 5) List<@NotBlank @Size(max = 255) String> attachmentIds
) {}
