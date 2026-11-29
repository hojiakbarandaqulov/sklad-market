package org.example.dto.order;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;

public record SaleRequest(@NotBlank @Size(max = 128) String idempotencyKey,
                          @NotNull PaymentMethod paymentMethod, @Positive Long customerId,
                          @NotBlank @Size(max = 120) String buyerName, @Size(max = 32) String buyerPhone,
                          @NotNull DeliveryMethod deliveryMethod,
                          @Size(max = 2000) String deliveryAddress,

                          @JsonInclude(JsonInclude.Include.NON_NULL)
                          @Schema(description = "Yetkazish nuqtasining geografik uzunligi. Latitude bilan birga yuboriladi.", example = "69.240073")
                          BigDecimal longitude,

                          @JsonInclude(JsonInclude.Include.NON_NULL)
                          @Schema(description = "Yetkazish nuqtasining geografik kengligi. Longitude bilan birga yuboriladi.", example = "41.299496")
                          BigDecimal latitude,

                          @Size(max = 255) String attachmentId,
                          @NotEmpty @Size(max = 100) List<@NotNull @Valid Item> items) {
    public enum PaymentMethod {CASH, CASHLESS, TRANSFER, CREDIT}

    public enum DeliveryMethod {PICKUP, DELIVERY}

    public record Item(@NotNull @Positive Long productId,
                       @NotNull @Positive @Digits(integer = 16, fraction = 3) BigDecimal quantity,
                       @NotNull @Positive @Digits(integer = 16, fraction = 3) BigDecimal unitPrice,
                       @JsonInclude(JsonInclude.Include.NON_NULL)
                       @DecimalMin(value = "0", message = "{sale.discount.invalid}")
                       @DecimalMax(value = "100", message = "{sale.discount.invalid}") @Digits(integer = 3, fraction = 2)
                       @Schema(description = "Chegirma foizi. unitPrice chegirmagacha bo'lgan narx.", example = "5")
                       BigDecimal discountPercent) {
        public Item(Long productId, BigDecimal quantity, BigDecimal unitPrice) {
            this(productId, quantity, unitPrice, null);
        }
    }
}
