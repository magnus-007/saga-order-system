package dev.sagaorders.chaos;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Failure-matrix row 8: broker down for 60 seconds. Expected: the outboxes fill, then drain;
 * nothing is lost.
 *
 * Some orders are mid-saga when Kafka stops and more are placed while it is down (placing an
 * order needs only order-service's database). Sagas whose replies cannot arrive time out and
 * compensate, and the compensating commands queue in the outbox too. When Kafka returns, every
 * outbox drains, every saga ends, and every order has a reservation record: each ReserveStock
 * written during the outage reached inventory-service.
 */
@ExtendWith(InvariantsHold.class)
class Row08BrokerDownE2ETest {

    private static final Duration OUTAGE = Duration.ofSeconds(60);

    @BeforeAll
    static void testProfile() {
        Stack.ensure(Stack.Profile.TEST);
    }

    @Test
    void outboxesFillWhileKafkaIsDownAndDrainAfterwards() throws Exception {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "R08-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 1_500);
        Stack.putStock(admin, sku, 100);

        List<UUID> orders = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            orders.add(Stack.placeOrder(customer, sku, 1, "tok_ok"));
        }
        Instant stopped = Instant.now();
        Stack.composeActive("stop", "kafka");
        List<UUID> duringOutage = new ArrayList<>();
        try {
            for (int i = 0; i < 10; i++) {
                duringOutage.add(Stack.placeOrder(customer, sku, 1, "tok_ok"));
            }
            orders.addAll(duringOutage);

            long queued = Stack.await(Duration.ofSeconds(30), () -> {
                long n = unpublished("order", duringOutage);
                return n >= duringOutage.size() ? n : null;
            }, "the orders' commands to queue in order-service's outbox");
            assertThat(queued).as("ReserveStock for every order placed during the outage, still unsent")
                    .isGreaterThanOrEqualTo(duringOutage.size());

            Duration left = OUTAGE.minus(Duration.between(stopped, Instant.now()));
            if (!left.isNegative()) {
                Thread.sleep(left.toMillis());
            }
        } finally {
            Stack.composeActive("up", "-d", "--wait", "--wait-timeout", "300", "kafka");
        }

        for (UUID id : orders) {
            assertThat(Stack.awaitTerminalStatus(customer, id, Duration.ofMinutes(5))).isIn("CONFIRMED", "CANCELLED");
        }
        for (String service : new String[]{"order", "inventory", "payment"}) {
            Stack.await(Duration.ofSeconds(60), () -> unpublishedAll(service) == 0 ? true : null,
                    service + "-service's outbox to drain");
        }
        assertThat(Stack.queryLong("inventory", "SELECT count(*) FROM reservations WHERE order_id = ANY(?)",
                (Object) orders.toArray(UUID[]::new)))
                .as("every order's stock step reached inventory-service (held, committed or released)")
                .isEqualTo(orders.size());
        assertThat(KafkaProbe.deadLetters(orders)).as("nothing dead-lettered").isEmpty();
    }

    private static long unpublished(String service, List<UUID> orderIds) {
        return Stack.queryLong(service, "SELECT count(*) FROM outbox WHERE published_at IS NULL AND message_key = ANY(?)",
                (Object) orderIds.stream().map(UUID::toString).toArray(String[]::new));
    }

    private static long unpublishedAll(String service) {
        return Stack.queryLong(service, "SELECT count(*) FROM outbox WHERE published_at IS NULL");
    }
}
