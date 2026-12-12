package org.example.service.impl;
import lombok.RequiredArgsConstructor;
import org.example.dto.order.SaleRequest;
import org.example.enums.AppLanguage;
import org.example.exp.AppBadException;
import org.example.service.ResourceBundleService;
import org.example.utils.OrderRequestUtils;
import java.math.BigDecimal;
@RequiredArgsConstructor
public class SaleRequestValidator {
    private final ResourceBundleService messageService;
    public void validate(SaleRequest request, AppLanguage language) {
        if (request.paymentMethod() == null || blank(request.buyerName())) {
            throw new AppBadException(messageService.getMessage("sale.buyer.payment.required", language));
        }
        if (request.deliveryMethod() == null) {
            throw new AppBadException(messageService.getMessage("sale.delivery.required", language));
        }
        validateDelivery(request, language);
        validateSaleAmounts(request, language);
    }
    private void validateDelivery(SaleRequest request, AppLanguage language) {
        if (request.deliveryMethod() != SaleRequest.DeliveryMethod.DELIVERY) {
            return;
        }
        if (blank(request.buyerPhone()) || blank(request.deliveryAddress())) {
            throw new AppBadException(messageService.getMessage("sale.delivery.required", language));
        }
        if (request.longitude() == null && request.latitude() == null) {
            return;
        }
        if (request.longitude() == null || request.latitude() == null) {
            throw new AppBadException(messageService.getMessage("order.coordinates.required", language));
        }
        if (!OrderRequestUtils.areCoordinatesValid(request.longitude(), request.latitude())) {
            throw new AppBadException(messageService.getMessage("order.coordinates.invalid", language));
        }
    }

    // Sotuv boshlanishidan oldin bir-biriga zid QQS va yetkazish sozlamalarini tekshiramiz.
    private void validateSaleAmounts(SaleRequest request, AppLanguage language) {
        validateVat(request.vatMode(), request.vatRate(), language);
        validateVat(request.deliveryVatMode(), request.deliveryVatRate(), language);
        if (request.deliveryMethod() == SaleRequest.DeliveryMethod.PICKUP) {
            if (request.deliveryPriceMode() != null || request.deliveryAmount() != null
                    || request.deliveryVatMode() != null || request.deliveryVatRate() != null
                    || !blank(request.vehicleNumber())) {
                throw new AppBadException(messageService.getMessage("sale.delivery.pricing.invalid", language));
            }
            return;
        }
        if (request.deliveryAmount() != null && request.deliveryPriceMode() == null) {
            throw new AppBadException(messageService.getMessage("sale.delivery.pricing.invalid", language));
        }
        if (request.deliveryPriceMode() == SaleRequest.DeliveryPriceMode.EXTRA
                && request.deliveryAmount() == null) {
            throw new AppBadException(messageService.getMessage("sale.delivery.pricing.invalid", language));
        }
        // Narx ichidagi yetkazish uchun alohida QQS hisoblanmaydi.
        if (request.deliveryPriceMode() != SaleRequest.DeliveryPriceMode.EXTRA
                && (request.deliveryVatMode() != null || request.deliveryVatRate() != null)) {
            throw new AppBadException(messageService.getMessage("sale.delivery.pricing.invalid", language));
        }
    }

    private void validateVat(SaleRequest.VatMode mode, BigDecimal rate, AppLanguage language) {
        if (mode == null || mode == SaleRequest.VatMode.NONE) {
            if (rate != null && rate.signum() != 0) {
                throw new AppBadException(messageService.getMessage("sale.vat.invalid", language));
            }
            return;
        }
        // Nol stavka ham mumkin, lekin stavka aniq yuborilishi kerak.
        if (rate == null || rate.signum() < 0 || rate.compareTo(new BigDecimal("100")) > 0) {
            throw new AppBadException(messageService.getMessage("sale.vat.invalid", language));
        }
    }


    private boolean blank(String text) { return text == null || text.isBlank(); }
}
