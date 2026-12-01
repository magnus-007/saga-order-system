package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.PricedOrder;

import java.util.UUID;

/** Everything written when an order is accepted: the order, its items and its saga row. */
public record NewOrder(UUID orderId, UUID sagaId, String customerId, String paymentToken, PricedOrder priced) {

    @Override
    public String toString() {
        return "NewOrder[orderId=" + orderId + ", sagaId=" + sagaId + ", customerId=" + customerId + "]";
    }
}
