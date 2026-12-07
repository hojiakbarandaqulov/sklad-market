package org.example.utils;
import org.example.dto.order.SaleRequest;
import org.example.dto.order.SaleTerms;
import java.math.BigDecimal;
import java.math.RoundingMode;
public final class SalePricing {
    private SalePricing() {}
    public static BigDecimal vat(BigDecimal amount, SaleRequest.VatMode mode, BigDecimal rate) {
        if (mode == null || mode == SaleRequest.VatMode.NONE) {
            return BigDecimal.ZERO;
        }
        if (mode == SaleRequest.VatMode.INCLUDED) {
            return amount.multiply(rate).divide(new BigDecimal("100").add(rate), 3, RoundingMode.HALF_UP);
        }
        return amount.multiply(rate).movePointLeft(2).setScale(3, RoundingMode.HALF_UP);
    }
    public static BigDecimal total(BigDecimal goods, SaleTerms terms) {
        BigDecimal total = goods;
        if (terms.vatMode() == SaleRequest.VatMode.EXCLUDED) {
            total = total.add(vat(goods, terms.vatMode(), terms.vatRate()));
        }
        if (terms.deliveryPriceMode() == SaleRequest.DeliveryPriceMode.EXTRA) {
            total = total.add(terms.deliveryAmount());
            if (terms.deliveryVatMode() == SaleRequest.VatMode.EXCLUDED) {
                total = total.add(vat(terms.deliveryAmount(), terms.deliveryVatMode(), terms.deliveryVatRate()));
            }
        }
        return total;
    }
}
