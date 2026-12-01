package dev.sagaorders.order.domain;

import java.util.List;

/** What the customer asked for: SKUs and quantities only, no prices. */
public record OrderDraft(String currency, String paymentToken, List<OrderLine> lines) {

    public OrderDraft {
        lines = List.copyOf(lines);
    }

    @Override
    public String toString() {
        // paymentToken is never logged (spec section 7).
        return "OrderDraft[currency=" + currency + ", lines=" + lines + "]";
    }
}
