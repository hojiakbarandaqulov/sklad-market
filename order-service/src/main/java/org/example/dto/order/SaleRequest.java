package org.example.dto.order;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record SaleRequest(

        // So‘rovni takrorlashdan himoya.
        @NotBlank @Size(max = 128) String idempotencyKey,

        // To‘lov va mavjud mijoz.
        PaymentMethod paymentMethod,
        @Positive Long customerId,

        // Xaridor bilan aloqa.
        @Size(max = 120) String buyerName,
        @Size(max = 32) String buyerPhone,

        // Yetkazish usuli va manzili.
        DeliveryMethod deliveryMethod,
        @Size(max = 2000) String deliveryAddress,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Yetkazish nuqtasining geografik uzunligi. Latitude bilan birga yuboriladi.", example = "69.240073")
        BigDecimal longitude,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Yetkazish nuqtasining geografik kengligi. Longitude bilan birga yuboriladi.", example = "41.299496")
        BigDecimal latitude,

        // Sotuv hujjati va mahsulotlar.
        @Size(max = 255) String attachmentId,
        @NotEmpty @Size(max = 100) List<@NotNull @Valid Item> items,
        // MAHSULOTLAR QQS'I. Kiritilgan unitPrice narxlariga QQS qanday qo'llanishini bildiradi.
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Mahsulot QQS holati: INCLUDED, EXCLUDED yoki NONE.")
        VatMode vatMode,
        // QQS stavkasi foizda beriladi. QQS summasini backend hisoblaydi.
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2)
        @Schema(description = "Mahsulotlar uchun QQS foizi. Amaldagi stavka sotuv shartlariga ko'ra belgilanadi.")
        BigDecimal vatRate,
        // YETKAZISH HAQI. INCLUDED bo'lsa narx ichida, EXTRA bo'lsa alohida qo'shiladi.
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Yetkazish haqining mahsulot narxiga nisbatan holati.")
        DeliveryPriceMode deliveryPriceMode,
        // Shu sotuv valyutasidagi yetkazish narxi. QQS holati deliveryVatMode orqali belgilanadi.
        // Narx ichida bo'lsa ko'rsatiladigan ma'lumot, EXTRA bo'lsa to'lovga qo'shiladigan haq.
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @DecimalMin("0") @Digits(integer = 16, fraction = 3)
        @Schema(description = "Yetkazish summasi. INCLUDED holatida jami to'lovga qayta qo'shilmaydi.")
        BigDecimal deliveryAmount,
        // ALOHIDA YETKAZISH HAQINING QQS'I. Mahsulot QQS'idan farq qilishi mumkin.
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "EXTRA yetkazish haqiga QQS qo'llanish holati.")
        VatMode deliveryVatMode,
        // Alohida yetkazish haqining QQS foizi. Uning soliq summasini ham backend hisoblaydi.
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2)
        @Schema(description = "EXTRA yetkazish haqining QQS foizi.")
        BigDecimal deliveryVatRate,
        // AVTOMOBIL. Yetkazuvchi mashinaning davlat raqami; hali belgilanmagan bo'lsa yuborilmaydi.
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Size(max = 32)
        @Schema(description = "Yetkazuvchi avtomobilning davlat raqami.", example = "01 A 123 BC")
        String vehicleNumber,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Valid BuyerIdentity buyerIdentity,

        // Qarzga sotuv uchun tanlangan sana. Bo'sh bo'lsa shartnomadagi kunlar ishlatiladi.
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "CREDIT uchun ixtiyoriy to'lov sanasi.", example = "2027-02-10")
        LocalDate paymentDueDate,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "1–5 ta yuklangan chek ID'si. Fayllarning umumiy hajmi 3 MB gacha. attachmentId ham qabul qilinadi.")
        @Size(max = 5) List<@NotBlank @Size(max = 255) String> attachmentIds,
        @Schema(description = "CREDIT oldindan to'lovi: AMOUNT — summa, PERCENT — foiz.")
        @JsonInclude(JsonInclude.Include.NON_NULL) PrepaymentType prepaymentType,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @DecimalMin("0") @Digits(integer = 16, fraction = 3) BigDecimal prepaymentValue
) {
    public SaleRequest(String key, PaymentMethod payment, Long customerId, String name, String phone,
            DeliveryMethod delivery, String address, BigDecimal longitude, BigDecimal latitude, String attachment,
            List<Item> items, VatMode vatMode, BigDecimal vatRate, DeliveryPriceMode priceMode, BigDecimal amount,
            VatMode deliveryVatMode, BigDecimal deliveryVatRate, String vehicle, BuyerIdentity buyerIdentity,
            LocalDate paymentDueDate) {
        this(key, payment, customerId, name, phone, delivery, address, longitude, latitude, attachment, items,
                vatMode, vatRate, priceMode, amount, deliveryVatMode, deliveryVatRate, vehicle, buyerIdentity,
                paymentDueDate, null, null, null);
    }

    // Eski attachmentId ham yangi ro'yxat bilan bir xil tekshiruvdan o'tadi.
    public List<String> receiptIds() {
        java.util.LinkedHashSet<String> receipts = new java.util.LinkedHashSet<>();
        if (attachmentId != null && !attachmentId.isBlank()) {
            receipts.add(attachmentId.strip());
        }
        if (attachmentIds != null) {
            for (String id : attachmentIds) {
                if (id != null && !id.isBlank()) {
                    receipts.add(id.strip());
                }
            }
        }
        return List.copyOf(receipts);
    }

    public enum PrepaymentType { AMOUNT, PERCENT }

    public SaleRequest(String key, PaymentMethod payment, Long customerId, String name, String phone,
            DeliveryMethod delivery, String address, BigDecimal longitude, BigDecimal latitude, String attachment,
            List<Item> items, VatMode vatMode, BigDecimal vatRate, DeliveryPriceMode priceMode, BigDecimal amount,
            VatMode deliveryVatMode, BigDecimal deliveryVatRate, String vehicle, BuyerIdentity buyerIdentity) {
        this(key, payment, customerId, name, phone, delivery, address, longitude, latitude, attachment, items,
                vatMode, vatRate, priceMode, amount, deliveryVatMode, deliveryVatRate, vehicle, buyerIdentity, null);
    }

    // Oldingi Java chaqiruvlari uchun konstruktor saqlanadi.
    public SaleRequest(String key, PaymentMethod payment, Long customerId, String name, String phone,
            DeliveryMethod delivery, String address, BigDecimal longitude, BigDecimal latitude, String attachment,
            List<Item> items, VatMode vatMode, BigDecimal vatRate, DeliveryPriceMode priceMode, BigDecimal amount,
            VatMode deliveryVatMode, BigDecimal deliveryVatRate, String vehicle) {
        this(key, payment, customerId, name, phone, delivery, address, longitude, latitude, attachment, items,
                vatMode, vatRate, priceMode, amount, deliveryVatMode, deliveryVatRate, vehicle, null);
    }

    // Eski servis chaqiruvlari uchun. Yangi maydonlarning null qiymati hali ma'lumot berilmaganini bildiradi.
    public SaleRequest(String idempotencyKey, PaymentMethod paymentMethod, Long customerId,
                       String buyerName, String buyerPhone, DeliveryMethod deliveryMethod,
                       String deliveryAddress, BigDecimal longitude, BigDecimal latitude,
                       String attachmentId, List<Item> items) {
        this(idempotencyKey, paymentMethod, customerId, buyerName, buyerPhone, deliveryMethod,
                deliveryAddress, longitude, latitude, attachmentId, items,
                null, null, null, null, null, null, null);
    }

    // Kompaniya ID berilsa backend STIRni company-service'dan tekshirib oladi.
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties("type")
    public record BuyerIdentity(
            @Size(max=32) String stir,
            @Positive Long companyId
    ) {}

    public enum PaymentMethod {CASH, CASHLESS, TRANSFER, CREDIT}

    public enum DeliveryMethod {PICKUP, DELIVERY}

    public enum VatMode {
        // QQS kiritilgan narx ichida. Soliq summasi shu narxdan ajratib ko'rsatiladi.
        INCLUDED,
        // Kiritilgan narx QQSsiz. Hisoblangan soliq narx ustiga qo'shiladi.
        EXCLUDED,
        // Ushbu summa uchun QQS qo'llanmaydi.
        NONE
    }

    public enum DeliveryPriceMode {
        // Yetkazish haqi mahsulot narxining ichida, jami summaga takror qo'shilmaydi.
        INCLUDED,
        // Yetkazish haqi mahsulotlar summasiga alohida qo'shiladi.
        EXTRA
    }

    public record Item(
            @NotNull @Positive Long productId,
            @NotNull @Positive @Digits(integer = 16, fraction = 3) BigDecimal quantity,
            @NotNull @Positive @Digits(integer = 16, fraction = 3) BigDecimal unitPrice,
            @JsonInclude(JsonInclude.Include.NON_NULL)
            @DecimalMin(value = "0", message = "{sale.discount.invalid}")
            @DecimalMax(value = "100", message = "{sale.discount.invalid}") @Digits(integer = 3, fraction = 2)
            @Schema(description = "Chegirma foizi. unitPrice chegirmagacha bo'lgan narx.", example = "5")
            BigDecimal discountPercent
    ) {
        public Item(Long productId, BigDecimal quantity, BigDecimal unitPrice) {
            this(productId, quantity, unitPrice, null);
        }
    }
}
