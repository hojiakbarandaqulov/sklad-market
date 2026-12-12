package org.example.mapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.example.dto.order.*;
import org.example.entity.Order;
import org.example.utils.OrderRequestUtils;
import java.math.BigDecimal;
import java.util.List;

// Qo'lda mapping. Qiymat yuborilmasa rezerv vaqtida kelishilgan qiymat ishlatiladi.
public final class SaleTermsMapper {
    private SaleTermsMapper() {}
    public static SaleTerms read(String payload, ObjectMapper json) {
        if (payload == null) {
            return null;
        }
        try { return json.readValue(payload, SaleTerms.class); }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid reserved sale terms", ex);
        }
    }
    public static String write(SaleTerms terms, ObjectMapper json) {
        if (terms == null) {
            return null;
        }
        SaleTerms canonical = new SaleTerms(terms.deliveryMethod(), text(terms.buyerPhone()), text(terms.deliveryAddress()),
                number(terms.longitude()), number(terms.latitude()), terms.vatMode(), number(terms.vatRate()),
                terms.deliveryPriceMode(), number(terms.deliveryAmount()), terms.deliveryVatMode(),
                number(terms.deliveryVatRate()), text(terms.vehicleNumber()));
        try { return json.writeValueAsString(canonical); }
        catch (JsonProcessingException ex) { throw new IllegalStateException(ex); }
    }
    public static SaleRequest reservationRequest(SaleTerms terms) {
        return new SaleRequest(
                "reservation",
                SaleRequest.PaymentMethod.CASH,
                null,
                "reservation",
                terms.buyerPhone(),
                terms.deliveryMethod(),
                terms.deliveryAddress(),
                terms.longitude(),
                terms.latitude(),
                null,
                List.of(),
                terms.vatMode(),
                terms.vatRate(),
                terms.deliveryPriceMode(),
                terms.deliveryAmount(),
                terms.deliveryVatMode(),
                terms.deliveryVatRate(),
                terms.vehicleNumber()
            );
    }
    public static SaleRequest merge(SaleRequest request, Order order, SaleTerms saved) {
        SaleRequest.PaymentMethod paymentMethod = request.paymentMethod();
        if (paymentMethod == null) {
            paymentMethod = order.getPaymentMethod();
        }
        Long customerId = request.customerId();
        if (customerId == null) {
            customerId = order.getCustomerId();
        }
        String buyerName = request.buyerName();
        if (buyerName == null) {
            buyerName = order.getBuyerName();
        }
        if (saved == null) {
            saved = new SaleTerms(null, null, null, null, null, null, null, null, null, null, null, null);
        }
        SaleRequest.DeliveryMethod method = request.deliveryMethod();
        if (method == null) {
            method = saved.deliveryMethod();
        }
        String phone = request.buyerPhone();
        if (phone == null) {
            phone = saved.buyerPhone();
        }
        String address = request.deliveryAddress();
        BigDecimal longitude = request.longitude();
        BigDecimal latitude = request.latitude();
        SaleRequest.DeliveryPriceMode priceMode = request.deliveryPriceMode();
        BigDecimal amount = request.deliveryAmount();
        SaleRequest.VatMode shippingVat = request.deliveryVatMode();
        BigDecimal shippingRate = request.deliveryVatRate();
        String vehicle = request.vehicleNumber();
        // Yetkazish usuli almashtirilsa eski manzil va yetkazish haqi ko'r-ko'rona ko'chirilmaydi.
        if (method == saved.deliveryMethod() && method == SaleRequest.DeliveryMethod.DELIVERY) {
            if (address == null) {
                address = saved.deliveryAddress();
                if (longitude == null && latitude == null) {
                    longitude = saved.longitude();
                    latitude = saved.latitude();
                }
            }
            if (priceMode == null && amount == null && shippingVat == null && shippingRate == null) {
                priceMode = saved.deliveryPriceMode();
                amount = saved.deliveryAmount();
                shippingVat = saved.deliveryVatMode();
                shippingRate = saved.deliveryVatRate();
            }
            if (vehicle == null) {
                vehicle = saved.vehicleNumber();
            }
        }
        SaleRequest.VatMode vatMode = request.vatMode();
        BigDecimal vatRate = request.vatRate();
        if (vatMode == null && vatRate == null) {
            vatMode = saved.vatMode();
            vatRate = saved.vatRate();
        }
        return new SaleRequest(
                request.idempotencyKey(),
                paymentMethod,
                customerId,
                buyerName,
                phone,
                method,
                address,
                longitude,
                latitude,
                request.attachmentId(),
                request.items(),
                vatMode,
                vatRate,
                priceMode,
                amount,
                shippingVat,
                shippingRate,
                vehicle,
                request.buyerIdentity(),
                request.paymentDueDate()
            );
    }
    private static String text(String value) { return OrderRequestUtils.normalizeText(value); }
    private static BigDecimal number(BigDecimal value) {
        if (value == null) {
            return null;
        }
        return value.stripTrailingZeros();
    }
}
