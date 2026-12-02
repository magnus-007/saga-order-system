package dev.sagaorders.chaos;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/** Failure-matrix row 12: same idempotency key twice. One order; the repeat returns the same orderId. */
@ExtendWith(InvariantsHold.class)
class Row12IdempotencyKeyE2ETest {

    private static final String BODY_TEMPLATE =
            "{\"currency\":\"INR\",\"paymentToken\":\"tok_ok\",\"items\":[{\"sku\":\"%s\",\"quantity\":1}]}";

    @BeforeAll
    static void testProfile() {
        Stack.ensure(Stack.Profile.TEST);
    }

    @Test
    void repeatedAndConcurrentSubmissionsCreateOneOrder() throws Exception {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "R12-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 2_000);
        Stack.putStock(admin, sku, 10);
        String key = UUID.randomUUID().toString();
        String body = BODY_TEMPLATE.formatted(sku);

        List<Callable<Stack.Response>> calls = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            calls.add(() -> Stack.call("POST", "https://localhost:8080/api/v1/orders", customer, body,
                    Map.of("Idempotency-Key", key)));
        }
        List<String> ids = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (Future<Stack.Response> f : pool.invokeAll(calls)) {
                assertThat(f.get().status()).isEqualTo(202);
                ids.add(f.get().body().get("orderId").asString());
            }
        }
        // ...and once more after the fact
        Stack.Response again = Stack.call("POST", "https://localhost:8080/api/v1/orders", customer, body,
                Map.of("Idempotency-Key", key));
        ids.add(again.body().get("orderId").asString());

        assertThat(ids).containsOnly(ids.getFirst());
        UUID orderId = UUID.fromString(ids.getFirst());
        assertThat(Stack.awaitTerminalStatus(customer, orderId, Duration.ofSeconds(60))).isEqualTo("CONFIRMED");
        assertThat(Stack.stock(admin, sku).get("onHand").asInt()).as("one unit sold, once").isEqualTo(9);
    }
}
