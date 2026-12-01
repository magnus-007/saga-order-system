package dev.sagaorders.inventory.domain;

/**
 * Stock for one SKU. Immutable: every operation returns the new level, so a failed
 * all-or-nothing reservation never leaves a half-updated object behind.
 */
public record StockLevel(String sku, int onHand, int reserved) {

    public StockLevel {
        if (onHand < 0 || reserved < 0 || reserved > onHand) {
            throw new IllegalArgumentException("invalid stock level for " + sku + ": onHand=" + onHand
                    + ", reserved=" + reserved);
        }
    }

    public int available() {
        return onHand - reserved;
    }

    public StockLevel withOnHand(int newOnHand) {
        if (newOnHand < reserved) {
            throw new StockBelowReservedException(sku, newOnHand, reserved);
        }
        return new StockLevel(sku, newOnHand, reserved);
    }

    StockLevel reserve(int quantity) {
        return new StockLevel(sku, onHand, reserved + quantity);
    }

    StockLevel release(int quantity) {
        return new StockLevel(sku, onHand, reserved - quantity);
    }

    /** Goods leave the warehouse: both on-hand and reserved drop (spec section 7). */
    StockLevel commit(int quantity) {
        return new StockLevel(sku, onHand - quantity, reserved - quantity);
    }
}
