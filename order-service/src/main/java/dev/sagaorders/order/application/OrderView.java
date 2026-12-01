package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.OrderStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Read model of an order. Deliberately has no payment token. */
public record OrderView(UUID id, String customerId, OrderStatus status, String currency, long totalMinor,
                        String cancelReason, Instant createdAt, Instant updatedAt, List<Item> items) {

    public OrderView {
        items = List.copyOf(items);
    }

    public record Item(String sku, int quantity, long unitPriceMinor) {
    }
}
