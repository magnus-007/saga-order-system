package dev.sagaorders.inventory.api;

import dev.sagaorders.testsupport.TestJwt;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StockAdminApiTest extends ApiTestBase {

    private final String admin = TestJwt.admin(AUDIENCE);

    @Test
    void adminSetsAndReadsStock() {
        String sku = "SKU-" + UUID.randomUUID().toString().substring(0, 8);
        var put = api.put("/admin/v1/stock/" + sku, "{\"onHand\":7}").bearer(admin).send();
        assertThat(put.statusCode()).isEqualTo(200);
        assertThat(put.body()).contains("\"onHand\":7", "\"reserved\":0", "\"available\":7");

        assertThat(api.get("/admin/v1/stock/" + sku).bearer(admin).send().body()).contains("\"onHand\":7");
        assertThat(api.get("/admin/v1/stock/NOPE-404").bearer(admin).send().statusCode()).isEqualTo(404);
    }

    @Test
    void requiresAValidTokenWithTheAdminRoleAndThisAudience() {
        assertThat(api.get("/admin/v1/stock/X").send().statusCode()).isEqualTo(401);
        assertThat(api.get("/admin/v1/stock/X").bearer(TestJwt.admin("order-api")).send().statusCode()).isEqualTo(401);
        assertThat(api.get("/admin/v1/stock/X").bearer(TestJwt.token().audience(AUDIENCE).roles("admin").untrustedKey().sign())
                .send().statusCode()).isEqualTo(401);
        assertThat(api.get("/admin/v1/stock/X").bearer(TestJwt.customer("c1", AUDIENCE)).send().statusCode()).isEqualTo(403);
        assertThat(api.get("/api/v1/anything").bearer(admin).send().statusCode()).isEqualTo(403);
    }

    @Test
    void rejectsInvalidInput() {
        assertThat(api.put("/admin/v1/stock/A", "{\"onHand\":-1}").bearer(admin).send().statusCode()).isEqualTo(400);
        assertThat(api.put("/admin/v1/stock/A", "{}").bearer(admin).send().statusCode()).isEqualTo(400);
        assertThat(api.put("/admin/v1/stock/bad%20sku", "{\"onHand\":1}").bearer(admin).send().statusCode()).isEqualTo(400);
    }
}
