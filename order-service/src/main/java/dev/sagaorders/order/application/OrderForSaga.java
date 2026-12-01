package dev.sagaorders.order.application;

import java.util.List;
import java.util.UUID;

/** What the orchestrator needs from an order to build commands. Holds the payment token. */
public record OrderForSaga(UUID orderId, String currency, long totalMinor, String paymentToken, String cancelReason,
                           List<Line> lines) {

    public OrderForSaga {
        lines = List.copyOf(lines);
    }

    public record Line(String sku, int quantity) {
    }

    @Override
    public String toString() {
        return "OrderForSaga[orderId=" + orderId + "]";
    }
}
