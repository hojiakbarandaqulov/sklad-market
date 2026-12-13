package org.example.dto;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
// Rezerv bosqichida kelishilgan shartlar. Blok yuborilmasa eski API xulqi saqlanadi.
public record SaleTerms(

        // Yetkazish va xaridor bilan aloqa.
        @NotNull DeliveryMethod deliveryMethod,
        @Size(max=32) String buyerPhone,
        @Size(max=2000) String deliveryAddress,

        // Yetkazish nuqtasi.
        BigDecimal longitude,
        BigDecimal latitude,

        // QQS sotuvni yakunlashda tanlanadi. Maydonlar eski ma'lumotlarni o'qish uchun saqlanadi.
        VatMode vatMode,
        @DecimalMin("0") @DecimalMax("100") @Digits(integer=3,fraction=2) BigDecimal vatRate,

        // Yetkazish haqi va uning QQS holati.
        DeliveryPriceMode deliveryPriceMode,
        @DecimalMin("0") @Digits(integer=16,fraction=3) BigDecimal deliveryAmount,
        VatMode deliveryVatMode,
        @DecimalMin("0") @DecimalMax("100") @Digits(integer=3,fraction=2) BigDecimal deliveryVatRate,

        // Yetkazuvchi avtomobil raqami.
        @Size(max=32) String vehicleNumber
) {
    public SaleTerms withoutVat() {
        return new SaleTerms(
                deliveryMethod,
                buyerPhone,
                deliveryAddress,
                longitude,
                latitude,
                null,
                null,
                deliveryPriceMode,
                deliveryAmount,
                null,
                null,
                vehicleNumber
        );
    }
    public enum DeliveryMethod { PICKUP, DELIVERY }
    public enum VatMode { NONE, INCLUDED, EXCLUDED }
    public enum DeliveryPriceMode { INCLUDED, EXTRA }
}
