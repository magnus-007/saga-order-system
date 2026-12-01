package dev.sagaorders.payment.api;

import dev.sagaorders.payment.application.PaymentService;
import dev.sagaorders.testsupport.TestJwt;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentAdminApiTest extends ApiTestBase {

    @Autowired
    PaymentService payments;

    @Test
    void adminReadsAPaymentRecord() {
        UUID order = UUID.randomUUID();
        payments.charge(order, 4200, "INR", "tok_ok");

        var res = api.get("/admin/v1/payments/" + order).bearer(TestJwt.admin(AUDIENCE)).send();
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).contains("\"status\":\"CHARGED\"", "\"amountMinor\":4200").doesNotContain("tok_ok");

        assertThat(api.get("/admin/v1/payments/" + UUID.randomUUID()).bearer(TestJwt.admin(AUDIENCE)).send().statusCode())
                .isEqualTo(404);
        assertThat(api.get("/admin/v1/payments/nope").bearer(TestJwt.admin(AUDIENCE)).send().statusCode()).isEqualTo(404);
    }

    @Test
    void requiresAValidAdminTokenForThisAudience() {
        String path = "/admin/v1/payments/" + UUID.randomUUID();
        assertThat(api.get(path).send().statusCode()).isEqualTo(401);
        assertThat(api.get(path).bearer(TestJwt.admin("order-api")).send().statusCode()).isEqualTo(401);
        assertThat(api.get(path).bearer(TestJwt.customer("c1", AUDIENCE)).send().statusCode()).isEqualTo(403);
    }
}
