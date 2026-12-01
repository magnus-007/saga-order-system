package dev.sagaorders.inventory.domain;

public class StockBelowReservedException extends RuntimeException {

    public StockBelowReservedException(String sku, int requested, int reserved) {
        super("Cannot set on-hand of " + sku + " to " + requested + ": " + reserved + " units are reserved");
    }
}
