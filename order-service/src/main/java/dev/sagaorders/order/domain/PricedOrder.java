package dev.sagaorders.order.domain;

import java.util.List;

public record PricedOrder(String currency, long totalMinor, List<Line> lines) {

    public PricedOrder {
        lines = List.copyOf(lines);
    }

    public record Line(String sku, int quantity, long unitPriceMinor) {
    }
}
