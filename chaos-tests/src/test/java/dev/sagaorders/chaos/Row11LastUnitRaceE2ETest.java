package dev.sagaorders.chaos;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/** Failure-matrix row 11: 50 parallel orders for a SKU with stock 1. Exactly one CONFIRMED. */
@ExtendWith(InvariantsHold.class)
class Row11LastUnitRaceE2ETest {

    @BeforeAll
    static void testProfile() {
        Stack.ensure(Stack.Profile.TEST); // raises the per-customer rate limit for this burst
    }

    @Test
    void fiftyOrdersForTheLastUnitConfirmExactlyOne() throws Exception {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "R11-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 1_000);
        Stack.putStock(admin, sku, 1);

        List<Callable<UUID>> orders = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            orders.add(() -> Stack.placeOrder(customer, sku, 1, "tok_ok"));
        }
        List<UUID> ids = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(50)) {
            for (Future<UUID> f : pool.invokeAll(orders)) {
                ids.add(f.get());
            }
        }

        List<String> outcomes = new ArrayList<>();
        for (UUID id : ids) {
            outcomes.add(Stack.awaitTerminalStatus(customer, id, Duration.ofSeconds(120)));
        }
        assertThat(outcomes).filteredOn("CONFIRMED"::equals).hasSize(1);
        assertThat(outcomes).filteredOn("CANCELLED"::equals).hasSize(49);
        JsonNode stock = Stack.stock(admin, sku);
        assertThat(stock.get("onHand").asInt()).isZero();
        assertThat(stock.get("reserved").asInt()).isZero();
        UUID winner = ids.get(outcomes.indexOf("CONFIRMED"));
        assertThat(Stack.payment(admin, winner).get("status").asString()).isEqualTo("CHARGED");
    }
}
