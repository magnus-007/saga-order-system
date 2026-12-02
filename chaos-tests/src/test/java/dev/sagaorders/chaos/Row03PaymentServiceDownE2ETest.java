package dev.sagaorders.chaos;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Failure-matrix row 3: payment service down for 2 minutes (container stopped). Expected: the
 * charge times out, the saga refunds or voids, stock is released, the order is CANCELLED, and
 * the late charge is rejected (the orchestrator ignores PaymentCharged while refunding).
 */
@ExtendWith(InvariantsHold.class)
class Row03PaymentServiceDownE2ETest {

    @BeforeAll
    static void testProfile() {
        Stack.ensure(Stack.Profile.TEST);
    }

    @Test
    void paymentOutageEndsInRefundOrVoidAndCancellation() throws Exception {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "R03-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 7_000);
        Stack.putStock(admin, sku, 5);

        Stack.composeActive("stop", "payment-service");
        Instant down = Instant.now();
        UUID orderId;
        try {
            orderId = Stack.placeOrder(customer, sku, 1, "tok_ok");
            // Re-sends used up while payment is down: the saga starts compensating.
            Stack.awaitSagaState(admin, orderId, "REFUNDING_PAYMENT", Duration.ofSeconds(90));
            assertThat(Stack.order(customer, orderId).get("status").asString()).isEqualTo("PENDING");
            Thread.sleep(Math.max(0, Duration.ofMinutes(2).minus(Duration.between(down, Instant.now())).toMillis()));
        } finally {
            Stack.composeActive("start", "payment-service");
        }

        assertThat(Stack.awaitTerminalStatus(customer, orderId, Duration.ofSeconds(120))).isEqualTo("CANCELLED");
        assertThat(Stack.order(customer, orderId).get("cancelReason").asString()).isEqualTo("TIMEOUT_CHARGING_PAYMENT");
        JsonNode stock = Stack.stock(admin, sku);
        assertThat(stock.get("onHand").asInt()).isEqualTo(5);
        assertThat(stock.get("reserved").asInt()).isZero();
        String payment = Stack.payment(admin, orderId).get("status").asString();
        assertThat(payment).isIn("REFUNDED", "VOIDED");
        if (payment.equals("REFUNDED")) {
            // The charge went through when the service came back, after the saga had given up.
            assertThat(Stack.stepNotes(admin, orderId)).contains("IGNORED_STALE_REPLY PaymentCharged");
        }
    }
}
