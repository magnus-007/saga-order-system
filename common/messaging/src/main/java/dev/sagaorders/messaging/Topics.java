package dev.sagaorders.messaging;

/** The four saga topics (spec section 7). Each consumed topic has a {@code <topic>.dlq}. */
public final class Topics {

    public static final String INVENTORY_COMMANDS = "inventory.commands";
    public static final String PAYMENT_COMMANDS = "payment.commands";
    public static final String SAGA_REPLIES = "order.saga-replies";
    public static final String ORDER_EVENTS = "order.events";

    private Topics() {
    }

    public static String deadLetter(String topic) {
        return topic + ".dlq";
    }
}
