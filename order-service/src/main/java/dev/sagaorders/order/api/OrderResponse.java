package dev.sagaorders.order.api;

import dev.sagaorders.order.application.OrderView;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderResponse(UUID orderId, String status, String currency, long totalMinor, String cancelReason,
                            Instant createdAt, Instant updatedAt, List<Item> items) {

    public record Item(String sku, int quantity, long unitPriceMinor) {
    }

    static OrderResponse from(OrderView v) {
        return new OrderResponse(v.id(), v.status().name(), v.currency(), v.totalMinor(), v.cancelReason(),
                v.createdAt(), v.updatedAt(),
                v.items().stream().map(i -> new Item(i.sku(), i.quantity(), i.unitPriceMinor())).toList());
    }
}
