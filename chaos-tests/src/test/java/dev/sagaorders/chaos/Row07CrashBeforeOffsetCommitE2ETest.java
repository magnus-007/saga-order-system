package dev.sagaorders.chaos;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Failure-matrix row 7: crash after handling, before the offset commit. Expected: the message is
 * redelivered and deduplicated.
 *
 * inventory-service runs with a test hook (deploy/docker-compose.crash-before-ack.yml) that
 * halts the JVM, like kill -9, right after the transaction handling a CommitStock commits and
 * before the Kafka offset is committed. Docker restarts the container; Kafka redelivers the same
 * CommitStock, and the inbox must skip it, so stock drops exactly once.
 */
@ExtendWith(InvariantsHold.class)
class Row07CrashBeforeOffsetCommitE2ETest {

    private static final Pattern HALTED =
            Pattern.compile("TEST HOOK crash-before-ack: halting after committing CommitStock ([0-9a-f-]{36})");

    @BeforeAll
    static void crashBeforeAck() {
        Stack.ensure(Stack.Profile.TEST_CRASH_BEFORE_ACK);
    }

    @AfterAll
    static void normalAcks() {
        Stack.ensure(Stack.Profile.TEST);
    }

    @Test
    void theRedeliveredCommandIsSkippedByTheInbox() {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "R07-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 4_000);
        Stack.putStock(admin, sku, 10);
        Instant start = Instant.now();

        UUID orderId = Stack.placeOrder(customer, sku, 3, "tok_ok");

        assertThat(Stack.awaitTerminalStatus(customer, orderId, Duration.ofSeconds(180))).isEqualTo("CONFIRMED");

        // The fault really happened: the process died after committing, and the same message came back.
        // The order can confirm first (the relay publishes StockCommitted at once after the restart);
        // the redelivery waits until Kafka drops the dead consumer (45 s session timeout) and
        // hands its partition to the restarted one.
        String logs = Stack.await(Duration.ofSeconds(150), () -> {
            String l = Stack.logsSince(start.minusSeconds(5), "inventory-service");
            return HALTED.matcher(l).find() && l.contains("Skipped duplicate CommitStock") ? l : null;
        }, "inventory-service to halt and then skip the redelivered CommitStock");
        Matcher m = HALTED.matcher(logs);
        assertThat(m.find()).isTrue();
        String messageId = m.group(1);
        assertThat(logs).contains("Skipped duplicate CommitStock " + messageId);
        assertThat(Stack.queryLong("inventory", "SELECT count(*) FROM processed_messages WHERE message_id = ?::uuid",
                messageId)).isOne();

        // ...and the effect happened once.
        JsonNode stock = Stack.stock(admin, sku);
        assertThat(stock.get("onHand").asInt()).isEqualTo(7);
        assertThat(stock.get("reserved").asInt()).isZero();
        assertThat(Stack.queryLong("inventory", "SELECT count(*) FROM reservations WHERE order_id = ? AND status = 'COMMITTED'",
                orderId)).isOne();
        assertThat(Stack.payment(admin, orderId).get("status").asString()).isEqualTo("CHARGED");
    }
}
