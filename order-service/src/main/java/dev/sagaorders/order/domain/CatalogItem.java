package dev.sagaorders.order.domain;

/** A sellable SKU. Prices live only here, never in client requests (spec section 10). */
public record CatalogItem(String sku, long unitPriceMinor, String currency, boolean active) {

    public CatalogItem {
        if (unitPriceMinor <= 0) {
            throw new IllegalArgumentException("unitPriceMinor must be positive");
        }
        if (currency == null || !currency.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("currency must be an ISO 4217 code");
        }
    }
}
