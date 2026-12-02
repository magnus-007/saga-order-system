package dev.sagaorders.chaos;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Failure-matrix row 6: crash after commit, before publish. Expected: the message is published
 * after the restart and the saga completes.
 *
 * The relay window is normally 200 ms, too short to hit reliably, so order-service starts with
 * its relay switched off (deploy/docker-compose.relay-paused.yml). The order and its
 * ReserveStock command are committed together; the test proves the command is in the outbox and
 * not on Kafka, kills the process with SIGKILL, and restarts it with the relay on.
 */
@ExtendWith(InvariantsHold.class)
class Row06CrashBeforePublishE2ETest {

    @BeforeAll
    static void relayPaused() {
        Stack.ensure(Stack.Profile.TEST_RELAY_PAUSED);
    }

    @AfterAll
    static void relayRunning() {
        Stack.ensure(Stack.Profile.TEST);
    }

    @Test
    void aCommittedCommandIsPublishedAfterTheCrash() throws Exception {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "R06-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 2_500);
        Stack.putStock(admin, sku, 5);

        UUID orderId = Stack.placeOrder(customer, sku, 2, "tok_ok");

        // Committed with the order, but not sent.
        UUID commandId = reserveStockRow(orderId);
        assertThat(publishedAt(commandId)).as("published_at before the crash").isNull();
        assertThat(KafkaProbe.messages(KafkaProbe.SAGA_TOPICS, List.of(orderId))).isEmpty();

        Stack.composeActive("kill", "order-service");
        Stack.restartUnder(Stack.Profile.TEST, "order-service");

        assertThat(Stack.awaitTerminalStatus(customer, orderId, Duration.ofSeconds(120))).isEqualTo("CONFIRMED");
        assertThat(publishedAt(commandId)).as("published_at after the restart").isNotNull();
        assertThat(Stack.queryLong("order", """
                SELECT count(*) FROM outbox WHERE message_key = ? AND payload->>'type' = 'ReserveStock'""",
                orderId.toString())).as("no second copy of the command was written").isOne();
        assertThat(KafkaProbe.messages(List.of("inventory.commands"), List.of(orderId)))
                .filteredOn(m -> m.type().equals("ReserveStock"))
                .as("the ReserveStock on Kafka is the committed row itself (re-sends keep its id)")
                .isNotEmpty()
                .allSatisfy(m -> assertThat(m.messageId()).isEqualTo(commandId));
        assertThat(Stack.stock(admin, sku).get("onHand").asInt()).isEqualTo(3);
    }

    private static UUID reserveStockRow(UUID orderId) throws Exception {
        try (Connection c = Stack.reader("order"); PreparedStatement ps = c.prepareStatement("""
                SELECT id FROM outbox WHERE message_key = ? AND payload->>'type' = 'ReserveStock'""")) {
            ps.setString(1, orderId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).as("ReserveStock committed with the order").isTrue();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static java.sql.Timestamp publishedAt(UUID outboxId) throws Exception {
        try (Connection c = Stack.reader("order");
             PreparedStatement ps = c.prepareStatement("SELECT published_at FROM outbox WHERE id = ?")) {
            ps.setObject(1, outboxId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getTimestamp(1);
            }
        }
    }
}
