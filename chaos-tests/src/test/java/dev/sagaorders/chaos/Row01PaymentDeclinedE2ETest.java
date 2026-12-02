package dev.sagaorders.chaos;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Failure-matrix row 1: payment declined (tok_decline). Stock released, order CANCELLED, no charge. */
@ExtendWith(InvariantsHold.class)
class Row01PaymentDeclinedE2ETest {

    @BeforeAll
    static void testProfile() {
        Stack.ensure(Stack.Profile.TEST);
    }

    @Test
    void declinedPaymentReleasesStockAndCancels() {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "R01-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 5_000);
        Stack.putStock(admin, sku, 5);

        UUID orderId = Stack.placeOrder(customer, sku, 2, "tok_decline");

        assertThat(Stack.awaitTerminalStatus(customer, orderId, Duration.ofSeconds(60))).isEqualTo("CANCELLED");
        assertThat(Stack.order(customer, orderId).get("cancelReason").asString()).isEqualTo("PAYMENT_DECLINED");
        JsonNode stock = Stack.stock(admin, sku);
        assertThat(stock.get("onHand").asInt()).isEqualTo(5);
        assertThat(stock.get("reserved").asInt()).isZero();
        assertThat(Stack.payment(admin, orderId).get("status").asString()).isEqualTo("DECLINED");
        assertThat(Stack.saga(admin, orderId).get("state").asString()).isEqualTo("CANCELLED");
    }
}
