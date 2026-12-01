package dev.sagaorders.messaging;

import java.util.Map;
import java.util.Set;

/** Every message type and the topic it travels on (spec section 7). */
public final class MessageTypes {

    public static final String RESERVE_STOCK = "ReserveStock";
    public static final String RELEASE_STOCK = "ReleaseStock";
    public static final String COMMIT_STOCK = "CommitStock";
    public static final String CHARGE_PAYMENT = "ChargePayment";
    public static final String REFUND_PAYMENT = "RefundPayment";
    public static final String STOCK_RESERVED = "StockReserved";
    public static final String STOCK_RESERVATION_FAILED = "StockReservationFailed";
    public static final String STOCK_RELEASED = "StockReleased";
    public static final String STOCK_COMMITTED = "StockCommitted";
    public static final String PAYMENT_CHARGED = "PaymentCharged";
    public static final String PAYMENT_DECLINED = "PaymentDeclined";
    public static final String PAYMENT_REFUNDED = "PaymentRefunded";
    public static final String ORDER_CONFIRMED = "OrderConfirmed";
    public static final String ORDER_CANCELLED = "OrderCancelled";

    private static final Map<String, String> TOPIC = Map.ofEntries(
            Map.entry(RESERVE_STOCK, Topics.INVENTORY_COMMANDS),
            Map.entry(RELEASE_STOCK, Topics.INVENTORY_COMMANDS),
            Map.entry(COMMIT_STOCK, Topics.INVENTORY_COMMANDS),
            Map.entry(CHARGE_PAYMENT, Topics.PAYMENT_COMMANDS),
            Map.entry(REFUND_PAYMENT, Topics.PAYMENT_COMMANDS),
            Map.entry(STOCK_RESERVED, Topics.SAGA_REPLIES),
            Map.entry(STOCK_RESERVATION_FAILED, Topics.SAGA_REPLIES),
            Map.entry(STOCK_RELEASED, Topics.SAGA_REPLIES),
            Map.entry(STOCK_COMMITTED, Topics.SAGA_REPLIES),
            Map.entry(PAYMENT_CHARGED, Topics.SAGA_REPLIES),
            Map.entry(PAYMENT_DECLINED, Topics.SAGA_REPLIES),
            Map.entry(PAYMENT_REFUNDED, Topics.SAGA_REPLIES),
            Map.entry(ORDER_CONFIRMED, Topics.ORDER_EVENTS),
            Map.entry(ORDER_CANCELLED, Topics.ORDER_EVENTS));

    private MessageTypes() {
    }

    public static Set<String> all() {
        return TOPIC.keySet();
    }

    public static String topicOf(String type) {
        String topic = TOPIC.get(type);
        if (topic == null) {
            throw new IllegalArgumentException("Unknown message type " + type);
        }
        return topic;
    }
}
