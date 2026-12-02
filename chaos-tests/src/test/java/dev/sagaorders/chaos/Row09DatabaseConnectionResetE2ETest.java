package dev.sagaorders.chaos;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Failure-matrix row 9: database connection reset. Expected: the transaction rolls back and
 * retries; no partial state.
 *
 * The services reach Postgres through Toxiproxy in the test profile. While a burst of orders is
 * mid-saga, every database connection of all three services is reset (TCP RST) for 5 seconds:
 * longer than the 3 attempts (~1.5 s) that used to send a message to the DLQ, so this also
 * proves transient errors are retried until the database is back (ADR-0012), not dead-lettered.
 */
@ExtendWith(InvariantsHold.class)
class Row09DatabaseConnectionResetE2ETest {

    private static final Duration RESET_FOR = Duration.ofSeconds(5);

    @BeforeAll
    static void testProfile() {
        Stack.ensure(Stack.Profile.TEST);
    }

    @Test
    void sagasFinishCleanlyAfterTheirConnectionsAreReset() throws Exception {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "R09-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 2_000);
        Stack.putStock(admin, sku, 100);

        List<Callable<UUID>> burst = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            burst.add(() -> Stack.placeOrder(customer, sku, 1, "tok_ok"));
        }
        List<UUID> orders = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(20)) {
            for (Future<UUID> f : pool.invokeAll(burst)) {
                orders.add(f.get());
            }
        }

        Instant resetAt = Instant.now();
        Stack.resetDatabaseConnections("row9-reset");
        try {
            Thread.sleep(RESET_FOR.toMillis());
        } finally {
            Stack.removeToxic("row9-reset");
        }

        for (UUID id : orders) {
            assertThat(Stack.awaitTerminalStatus(customer, id, Duration.ofSeconds(120)))
                    .as("order %s", id).isEqualTo("CONFIRMED");
        }

        // The fault really happened: the services lost their database connections.
        String logs = Stack.logsSince(resetAt.minusSeconds(1), Stack.SERVICES);
        assertThat(logs).containsAnyOf("I/O error", "Connection reset", "connection has been closed",
                "Connection is not available", "This connection has been closed");

        // No partial state: one reservation and one payment per order, all final, stock exact.
        Object ids = orders.toArray(UUID[]::new);
        assertThat(Stack.queryLong("inventory", "SELECT count(*) FROM reservations WHERE order_id = ANY(?) AND status = 'COMMITTED'", ids))
                .isEqualTo(orders.size());
        assertThat(Stack.queryLong("payment", "SELECT count(*) FROM payments WHERE order_id = ANY(?) AND status = 'CHARGED'", ids))
                .isEqualTo(orders.size());
        assertThat(Stack.stock(admin, sku).get("onHand").asInt()).isEqualTo(100 - orders.size());
        assertThat(Stack.stock(admin, sku).get("reserved").asInt()).isZero();
        assertThat(KafkaProbe.deadLetters(orders)).as("transient database errors are retried, never dead-lettered").isEmpty();
    }
}
