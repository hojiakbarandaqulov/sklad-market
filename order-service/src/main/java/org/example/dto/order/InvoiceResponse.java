package org.example.dto.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record InvoiceResponse(String number,
                              Long orderId,
                              Long companyId,
                              Long buyerId,
                              Long leadId,
                              String currency,
                              String buyerName,
                              String buyerPhone,
                              SaleRequest.DeliveryMethod deliveryMethod,
                              String deliveryAddress,
                              BigDecimal longitude,
                              BigDecimal latitude,
                              SaleRequest.PaymentMethod paymentMethod,
                              String paymentStatus,
                              Long customerId,
                              @lombok.With String companyName,
                              String contractNumber,
                              LocalDate paymentDueDate,
                              String attachmentId,
                              // Yakuniy to'lanadigan summa. Yangi hisoblashda chegirma, QQS va yetkazish hisobga olinadi.
                              BigDecimal totalAmount, Instant issuedAt, List<Item> items,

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
                              BigDecimal amountWithoutVat) {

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
                issuedAt, items, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    public record Item(Long productId, String productName, BigDecimal quantity,
                       BigDecimal unitPrice, BigDecimal lineAmount,
                       BigDecimal discountPercent, BigDecimal discountAmount, BigDecimal finalUnitPrice) {
        public Item(Long productId, String productName, BigDecimal quantity,
                    BigDecimal unitPrice, BigDecimal lineAmount) {
            this(productId, productName, quantity, unitPrice, lineAmount, null, null, null);
        }
    }
}
