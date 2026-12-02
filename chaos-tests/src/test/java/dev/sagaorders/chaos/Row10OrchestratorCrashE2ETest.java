package dev.sagaorders.chaos;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Failure-matrix row 10: orchestrator crash mid-saga (order-service killed). Expected: the saga
 * resumes from saga_instances and its timeouts still fire.
 *
 * Inventory is stopped so the saga waits in RESERVING_STOCK; order-service is killed (SIGKILL)
 * and restarted. With inventory still down, only the restarted sweeper can move the saga: it
 * re-sends twice and then compensates. Inventory then returns and the saga finishes CANCELLED.
 */
@ExtendWith(InvariantsHold.class)
class Row10OrchestratorCrashE2ETest {

    @BeforeAll
    static void testProfile() {
        Stack.ensure(Stack.Profile.TEST);
    }

    @Test
    void sagaResumesAndTimeoutsFireAfterARestart() {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "R10-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 3_000);
        Stack.putStock(admin, sku, 5);

        Stack.composeActive("stop", "inventory-service");
        UUID orderId;
        try {
            orderId = Stack.placeOrder(customer, sku, 2, "tok_ok");
            Stack.composeActive("kill", "order-service");
            Stack.composeActive("up", "-d", "--wait", "--wait-timeout", "300", "order-service");
            Instant restarted = Instant.now();

            String fresh = Stack.adminToken();
            Stack.awaitSagaState(fresh, orderId, "RELEASING_STOCK", Duration.ofSeconds(90));
            JsonNode steps = Stack.saga(fresh, orderId).get("steps");
            List<String> afterRestart = new java.util.ArrayList<>();
            steps.forEach(s -> {
                if (Instant.parse(s.get("at").asString()).isAfter(restarted.minusSeconds(2))) {
                    afterRestart.add(s.get("note").asString());
                }
            });
            assertThat(afterRestart).as("timeouts fired by the restarted service").contains("TIMEOUT");
        } finally {
            Stack.composeActive("start", "inventory-service");
        }

        assertThat(Stack.awaitTerminalStatus(customer, orderId, Duration.ofSeconds(120))).isEqualTo("CANCELLED");
        assertThat(Stack.order(customer, orderId).get("cancelReason").asString()).isEqualTo("TIMEOUT_RESERVING_STOCK");
        JsonNode stock = Stack.stock(Stack.adminToken(), sku);
        assertThat(stock.get("onHand").asInt()).isEqualTo(5);
        assertThat(stock.get("reserved").asInt()).as("the late reservation was released").isZero();
    }
}
