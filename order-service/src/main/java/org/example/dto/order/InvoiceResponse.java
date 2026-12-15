package org.example.dto.order;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.example.utils.OrderRequestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@com.fasterxml.jackson.annotation.JsonIgnoreProperties("buyerType")
public record InvoiceResponse(

        // Invoice va buyurtma identifikatorlari.
        String number,
        Long orderId,
        Long companyId,
        Long buyerId,
        Long leadId,

        // Valyuta va xaridor.
        String currency,
        String buyerName,
        String buyerPhone,

        // Yetkazish manzili va koordinatalari.
        SaleRequest.DeliveryMethod deliveryMethod,
        String deliveryAddress,
        BigDecimal longitude,
        BigDecimal latitude,

        // To‘lov, mijoz va shartnoma.
        SaleRequest.PaymentMethod paymentMethod,
        @lombok.With String paymentStatus,
        Long customerId,
        @lombok.With String companyName,
        String contractNumber,
        LocalDate paymentDueDate,
        String attachmentId,

        // Yakuniy to‘lov va invoice tarkibi.
        // Yakuniy to'lanadigan summa. Yangi hisoblashda chegirma, QQS va yetkazish hisobga olinadi.
        BigDecimal totalAmount,
        Instant issuedAt,
        List<Item> items,
        // MAHSULOTLAR QQS'I. Chek chiqarilgan paytdagi holat va stavka saqlanadi.
        SaleRequest.VatMode vatMode,
        BigDecimal vatRate,
        // YETKAZISH. Narx ichidami yoki alohidami va uning kiritilgan summasi.
        SaleRequest.DeliveryPriceMode deliveryPriceMode,
        BigDecimal deliveryAmount,
        // Alohida yetkazish haqining sotuv paytidagi QQS holati va stavkasi.
        SaleRequest.VatMode deliveryVatMode,
        BigDecimal deliveryVatRate,
        // Yetkazuvchi avtomobil raqami. Eski yoki mashina belgilanmagan cheklarda null bo'ladi.
        String vehicleNumber,
        // HISOBLANGAN SUMMALAR. Bularni frontend yubormaydi, backend hisoblab qaytaradi.
        // Mahsulotlarning quantity * unitPrice yig'indisi, chegirma qo'llanishidan oldin.
        BigDecimal subtotalAmount,
        // Mahsulot qatorlaridagi chegirma summalarining yig'indisi.
        BigDecimal discountTotalAmount,
        // Mahsulotlar va alohida yetkazish haqining jami QQS summasi.
        BigDecimal vatAmount,
        // Alohida yetkazish uchun hisoblangan QQS. Bu vatAmount ichiga kiradi.
        BigDecimal deliveryVatAmount,
        // Chegirmadan keyingi yakuniy summaning QQSsiz qismi, alohida yetkazish bilan birga.
        BigDecimal amountWithoutVat,

        // Sotuv paytidagi tomonlar rekvizitlari.
        // Sotuv paytidagi rekvizitlar. Keyinchalik profil o‘zgarsa ham chek o‘zgarmaydi.
        String sellerStir,
        String buyerStir,
        Long buyerCompanyId,
        String sellerLogoUrl,
        List<String> attachmentIds,
        SaleRequest.PrepaymentType prepaymentType,
        BigDecimal prepaymentValue,
        @lombok.With BigDecimal paidAmount,
        BigDecimal remainingAmount
) {
    public InvoiceResponse(String number, Long orderId, Long companyId, Long buyerId, Long leadId,
            String currency, String buyerName, String buyerPhone, SaleRequest.DeliveryMethod deliveryMethod,
            String deliveryAddress, BigDecimal longitude, BigDecimal latitude, SaleRequest.PaymentMethod paymentMethod,
            String paymentStatus, Long customerId, String companyName, String contractNumber, LocalDate paymentDueDate,
            String attachmentId, BigDecimal totalAmount, Instant issuedAt, List<Item> items,
            SaleRequest.VatMode vatMode, BigDecimal vatRate, SaleRequest.DeliveryPriceMode deliveryPriceMode,
            BigDecimal deliveryAmount, SaleRequest.VatMode deliveryVatMode, BigDecimal deliveryVatRate,
            String vehicleNumber, BigDecimal subtotalAmount, BigDecimal discountTotalAmount, BigDecimal vatAmount,
            BigDecimal deliveryVatAmount, BigDecimal amountWithoutVat, String sellerStir, String buyerStir,
            Long buyerCompanyId, String sellerLogoUrl) {
        this(number, orderId, companyId, buyerId, leadId, currency, buyerName, buyerPhone, deliveryMethod,
                deliveryAddress, longitude, latitude, paymentMethod, paymentStatus, customerId, companyName,
                contractNumber, paymentDueDate, attachmentId, totalAmount, issuedAt, items, vatMode, vatRate,
                deliveryPriceMode, deliveryAmount, deliveryVatMode, deliveryVatRate, vehicleNumber, subtotalAmount,
                discountTotalAmount, vatAmount, deliveryVatAmount, amountWithoutVat, sellerStir, buyerStir,
                buyerCompanyId, sellerLogoUrl, null, null, null, null, null);
    }

    public List<String> attachmentIds() {
        if (attachmentIds != null) {
            return attachmentIds;
        }
        return attachmentId == null ? List.of() : List.of(attachmentId);
    }

    public BigDecimal paidAmount() {
        if (paidAmount != null) {
            return paidAmount;
        }
        return paymentMethod == SaleRequest.PaymentMethod.CREDIT ? BigDecimal.ZERO : totalAmount;
    }

    public BigDecimal remainingAmount() {
        return totalAmount.subtract(paidAmount()).max(BigDecimal.ZERO);
    }

    @JsonProperty(value = "orderNumber", access = JsonProperty.Access.READ_ONLY)
    public String orderNumber() {
        return OrderRequestUtils.orderNumber(orderId, leadId);
    }

    // Eski servis chaqiruvlari uchun. Oldingi cheklarga yangi summalar avtomatik hisoblab qo'yilmaydi.
    public InvoiceResponse(String number, Long orderId, Long companyId, Long buyerId, Long leadId,
                           String currency, String buyerName, String buyerPhone,
                           SaleRequest.DeliveryMethod deliveryMethod, String deliveryAddress,
                           BigDecimal longitude, BigDecimal latitude, SaleRequest.PaymentMethod paymentMethod,
                           String paymentStatus, Long customerId, String companyName, String contractNumber,
                           LocalDate paymentDueDate, String attachmentId, BigDecimal totalAmount,
                           Instant issuedAt, List<Item> items) {
        this(number, orderId, companyId, buyerId, leadId, currency, buyerName, buyerPhone,
                deliveryMethod, deliveryAddress, longitude, latitude, paymentMethod, paymentStatus,
                customerId, companyName, contractNumber, paymentDueDate, attachmentId, totalAmount,
                issuedAt, items, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    public record Item(
            Long productId,
            String productName,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal lineAmount,
            BigDecimal discountPercent,
            BigDecimal discountAmount,
            BigDecimal finalUnitPrice
    ) {
        public Item(Long productId, String productName, BigDecimal quantity,
                    BigDecimal unitPrice, BigDecimal lineAmount) {
            this(productId, productName, quantity, unitPrice, lineAmount, null, null, null);
        }
    }
}
