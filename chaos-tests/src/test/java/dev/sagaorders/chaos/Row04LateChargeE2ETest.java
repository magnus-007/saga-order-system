package dev.sagaorders.chaos;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Failure-matrix row 4: the charge succeeds after the saga timed out. Injected with tok_slow,
 * which answers after 40 s in the test profile, past the 24 s the charging step waits in all.
 * Expected: refund issued, order CANCELLED, payment REFUNDED.
 */
@ExtendWith(InvariantsHold.class)
class Row04LateChargeE2ETest {

    @BeforeAll
    static void testProfile() {
        Stack.ensure(Stack.Profile.TEST);
    }

    @Test
    void aChargeThatLandsAfterTheTimeoutIsRefunded() {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "R04-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 8_000);
        Stack.putStock(admin, sku, 5);

        UUID orderId = Stack.placeOrder(customer, sku, 1, "tok_slow");

        assertThat(Stack.awaitTerminalStatus(customer, orderId, Duration.ofSeconds(120))).isEqualTo("CANCELLED");
        assertThat(Stack.order(customer, orderId).get("cancelReason").asString()).isEqualTo("TIMEOUT_CHARGING_PAYMENT");
        JsonNode payment = Stack.payment(admin, orderId);
        assertThat(payment.get("status").asString()).isEqualTo("REFUNDED");
        assertThat(payment.get("amountMinor").asLong()).isEqualTo(8_000);
        assertThat(Stack.stepNotes(admin, orderId)).contains("TIMEOUT", "IGNORED_STALE_REPLY PaymentCharged");
        JsonNode stock = Stack.stock(admin, sku);
        assertThat(stock.get("onHand").asInt()).isEqualTo(5);
        assertThat(stock.get("reserved").asInt()).isZero();
    }
}
