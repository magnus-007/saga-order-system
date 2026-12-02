package dev.sagaorders.chaos;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Failure-matrix row 2: out of stock (on-hand 0). Order CANCELLED, payment never called. */
@ExtendWith(InvariantsHold.class)
class Row02OutOfStockE2ETest {

    @BeforeAll
    static void testProfile() {
        Stack.ensure(Stack.Profile.TEST);
    }

    @Test
    void outOfStockCancelsWithoutTouchingPayment() {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "R02-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 5_000);
        Stack.putStock(admin, sku, 0);

        UUID orderId = Stack.placeOrder(customer, sku, 1, "tok_ok");

        assertThat(Stack.awaitTerminalStatus(customer, orderId, Duration.ofSeconds(60))).isEqualTo("CANCELLED");
        assertThat(Stack.order(customer, orderId).get("cancelReason").asString()).isEqualTo("OUT_OF_STOCK");
        assertThat(Stack.call("GET", "https://localhost:8083/admin/v1/payments/" + orderId, admin, null, Map.of())
                .status()).as("no payment record").isEqualTo(404);
        assertThat(Stack.stepNotes(admin, orderId)).doesNotContain("PaymentCharged", "PaymentDeclined");
    }
}
