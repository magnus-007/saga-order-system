package dev.sagaorders.inventory.messaging;

import dev.sagaorders.inventory.api.ApiTestBase;
import dev.sagaorders.inventory.application.InventoryCommandHandler;
import dev.sagaorders.inventory.application.StockAdminService;
import dev.sagaorders.messaging.Envelope;
import dev.sagaorders.messaging.InboundProcessor;
import dev.sagaorders.messaging.MessageCodec;
import dev.sagaorders.messaging.MessageTypes;
import dev.sagaorders.messaging.PoisonMessageException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Every handler receives the same message twice (spec section 12, service integration). */
class InventoryCommandHandlingTest extends ApiTestBase {

    @Autowired
    InboundProcessor processor;
    @Autowired
    InventoryCommandHandler handler;
    @Autowired
    MessageCodec codec;
    @Autowired
    StockAdminService stock;
    @Autowired
    JdbcClient jdbc;

    private final UUID saga = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();

    private String message(String type, Map<String, ?> payload) {
        return codec.encode(Envelope.create(type, saga, order, null, codec.payload(payload)));
    }

    private void deliver(String json) {
        processor.process(json, null, handler::handle);
    }

    private List<String> replies() {
        return jdbc.sql("SELECT payload->>'type' FROM outbox WHERE message_key = ? ORDER BY created_at, id")
                .param(order.toString()).query(String.class).list();
    }

    @Test
    void duplicateReserveHoldsStockOnceAndRepliesOnce() {
        String sku = "S-" + UUID.randomUUID().toString().substring(0, 8);
        stock.setOnHand(sku, 5);
        String reserve = message(MessageTypes.RESERVE_STOCK, Map.of("lines", List.of(Map.of("sku", sku, "quantity", 2))));

        deliver(reserve);
        deliver(reserve);

        assertThat(stock.find(sku).orElseThrow().reserved()).isEqualTo(2);
        assertThat(replies()).containsExactly(MessageTypes.STOCK_RESERVED);
    }

    @Test
    void fullHappyPathCommandsEachApplyOnce() {
        String sku = "S-" + UUID.randomUUID().toString().substring(0, 8);
        stock.setOnHand(sku, 5);
        String reserve = message(MessageTypes.RESERVE_STOCK, Map.of("lines", List.of(Map.of("sku", sku, "quantity", 2))));
        String commit = message(MessageTypes.COMMIT_STOCK, Map.of());

        deliver(reserve);
        deliver(commit);
        deliver(commit);

        assertThat(stock.find(sku).orElseThrow().onHand()).isEqualTo(3);
        assertThat(stock.find(sku).orElseThrow().reserved()).isZero();
        assertThat(replies()).containsExactly(MessageTypes.STOCK_RESERVED, MessageTypes.STOCK_COMMITTED);
    }

    @Test
    void outOfStockRepliesWithTheFailingSku() {
        String sku = "S-" + UUID.randomUUID().toString().substring(0, 8);
        stock.setOnHand(sku, 1);
        deliver(message(MessageTypes.RESERVE_STOCK, Map.of("lines", List.of(Map.of("sku", sku, "quantity", 2)))));

        assertThat(replies()).containsExactly(MessageTypes.STOCK_RESERVATION_FAILED);
        assertThat(jdbc.sql("SELECT payload->'payload'->>'sku' FROM outbox WHERE message_key = ?")
                .param(order.toString()).query(String.class).single()).isEqualTo(sku);
    }

    @Test
    void repliesCarryTheSagaAndCause() {
        String sku = "S-" + UUID.randomUUID().toString().substring(0, 8);
        stock.setOnHand(sku, 5);
        String reserve = message(MessageTypes.RESERVE_STOCK, Map.of("lines", List.of(Map.of("sku", sku, "quantity", 1))));
        deliver(reserve);

        Envelope reply = codec.decode(jdbc.sql("SELECT payload::text FROM outbox WHERE message_key = ?")
                .param(order.toString()).query(String.class).single());
        assertThat(reply.sagaId()).isEqualTo(saga);
        assertThat(reply.causationId()).isEqualTo(codec.decode(reserve).messageId());
    }

    @Test
    void poisonMessagesAreRejectedBeforeAnyWork() {
        assertThatThrownBy(() -> deliver("{\"type\":\"ReserveStock\"}")).isInstanceOf(PoisonMessageException.class);
        assertThat(replies()).isEmpty();
    }
}
