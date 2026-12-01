package dev.sagaorders.inventory.domain;

public record ReservationLine(String sku, int quantity) {

    public ReservationLine {
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
    }
}
