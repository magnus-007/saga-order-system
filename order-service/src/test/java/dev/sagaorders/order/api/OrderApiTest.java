package dev.sagaorders.order.api;

import dev.sagaorders.testsupport.TestJwt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderApiTest extends ApiTestBase {

    private static final String ORDER = """
            {"currency":"INR","paymentToken":"tok_ok","items":[
              {"sku":"BOOK-001","quantity":2},{"sku":"PEN-010","quantity":1}]}""";

    @Autowired
    JdbcClient jdbc;

    String customer;
    String token;

    @BeforeEach
    void seedCatalog() {
        String admin = TestJwt.admin(AUDIENCE);
        putCatalog(admin, "BOOK-001", 49_900, "INR", true);
        putCatalog(admin, "PEN-010", 2_500, "INR", true);
        putCatalog(admin, "RETIRED-1", 100, "INR", false);
        putCatalog(admin, "USD-ONLY", 100, "USD", true);
        customer = "customer-" + UUID.randomUUID();
        token = TestJwt.customer(customer, AUDIENCE);
    }

    private void putCatalog(String admin, String sku, long price, String currency, boolean active) {
        var res = api.put("/admin/v1/catalog/" + sku,
                "{\"unitPriceMinor\":" + price + ",\"currency\":\"" + currency + "\",\"active\":" + active + "}")
                .bearer(admin).send();
        assertThat(res.statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> place(String bearer, String key, String body) {
        return api.post("/api/v1/orders", body).bearer(bearer).header("Idempotency-Key", key).send();
    }

    static void assertProblemJson(HttpResponse<String> res) {
        assertThat(res.headers().firstValue("Content-Type"))
                .hasValueSatisfying(v -> assertThat(v).startsWith("application/problem+json"));
    }

    private static String orderId(HttpResponse<String> res) {
        Matcher m = Pattern.compile("\"orderId\":\"([0-9a-f-]{36})\"").matcher(res.body());
        assertThat(m.find()).as("orderId in %s", res.body()).isTrue();
        return m.group(1);
    }

    @Nested
    class Authentication {

        @Test
        void missingTokenIs401WithProblemJson() {
            var res = api.post("/api/v1/orders", ORDER).header("Idempotency-Key", UUID.randomUUID().toString()).send();
            assertThat(res.statusCode()).isEqualTo(401);
            assertThat(res.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(v -> assertThat(v).startsWith("Bearer"));
            assertProblemJson(res);
        }

        @Test
        void forgedSignatureIs401() {
            String forged = TestJwt.token().subject(customer).audience(AUDIENCE).roles("customer")
                    .scope("orders:write").untrustedKey().sign();
            assertThat(place(forged, UUID.randomUUID().toString(), ORDER).statusCode()).isEqualTo(401);
        }

        @Test
        void expiredTokenIs401() {
            String expired = TestJwt.token().subject(customer).audience(AUDIENCE).roles("customer")
                    .scope("orders:write").expiresAt(Instant.now().minusSeconds(600)).sign();
            assertThat(place(expired, UUID.randomUUID().toString(), ORDER).statusCode()).isEqualTo(401);
        }

        @Test
        void wrongAudienceIs401() {
            String other = TestJwt.customer(customer, "inventory-api");
            assertThat(place(other, UUID.randomUUID().toString(), ORDER).statusCode()).isEqualTo(401);
        }

        @Test
        void wrongIssuerIs401() {
            String other = TestJwt.token().issuer("https://evil.example/realms/saga").subject(customer)
                    .audience(AUDIENCE).roles("customer").scope("orders:write").sign();
            assertThat(place(other, UUID.randomUUID().toString(), ORDER).statusCode()).isEqualTo(401);
        }
    }

    @Nested
    class Authorization {

        @Test
        void placingWithoutOrdersWriteScopeIs403() {
            String noScope = TestJwt.token().subject(customer).audience(AUDIENCE).roles("customer").scope("profile").sign();
            var res = place(noScope, UUID.randomUUID().toString(), ORDER);
            assertThat(res.statusCode()).isEqualTo(403);
            assertProblemJson(res);
        }

        @Test
        void adminCannotPlaceOrders() {
            assertThat(place(TestJwt.admin(AUDIENCE), UUID.randomUUID().toString(), ORDER).statusCode()).isEqualTo(403);
        }

        @Test
        void customerCannotUseCatalogAdmin() {
            var res = api.put("/admin/v1/catalog/BOOK-001", "{\"unitPriceMinor\":1,\"currency\":\"INR\",\"active\":true}")
                    .bearer(token).send();
            assertThat(res.statusCode()).isEqualTo(403);
        }

        @Test
        void unknownPathsAreDenied() {
            assertThat(api.get("/api/v1/secret").bearer(token).send().statusCode()).isEqualTo(403);
        }

        @Test
        void anotherCustomersOrderIs404() {
            String id = orderId(place(token, UUID.randomUUID().toString(), ORDER));
            String intruder = TestJwt.customer("customer-" + UUID.randomUUID(), AUDIENCE);

            assertThat(api.get("/api/v1/orders/" + id).bearer(intruder).send().statusCode()).isEqualTo(404);
            assertThat(api.get("/api/v1/orders/" + id).bearer(token).send().statusCode()).isEqualTo(200);
        }

        @Test
        void unknownAndMalformedIdsAre404() {
            assertThat(api.get("/api/v1/orders/" + UUID.randomUUID()).bearer(token).send().statusCode()).isEqualTo(404);
            assertThat(api.get("/api/v1/orders/not-a-uuid").bearer(token).send().statusCode()).isEqualTo(404);
        }
    }

    @Nested
    class PlacingOrders {

        @Test
        void acceptsOrderAndCreatesPendingOrderWithSaga() {
            var res = place(token, UUID.randomUUID().toString(), ORDER);

            assertThat(res.statusCode()).isEqualTo(202);
            String id = orderId(res);
            assertThat(res.body()).contains("\"status\":\"PENDING\"");
            assertThat(res.headers().firstValue("Location")).hasValue("/api/v1/orders/" + id);

            var order = api.get("/api/v1/orders/" + id).bearer(token).send();
            assertThat(order.body()).contains("\"totalMinor\":102300").doesNotContain("tok_ok");

            assertThat(jdbc.sql("SELECT customer_id FROM orders WHERE id = ?::uuid").param(id).query(String.class).single())
                    .isEqualTo(customer);
            assertThat(jdbc.sql("SELECT state FROM saga_instances WHERE order_id = ?::uuid").param(id).query(String.class).single())
                    .isEqualTo("RESERVING_STOCK");
            assertThat(jdbc.sql("""
                    SELECT l.note FROM saga_step_log l JOIN saga_instances s ON s.id = l.saga_id
                    WHERE s.order_id = ?::uuid""").param(id).query(String.class).list())
                    .containsExactly("ORDER_PLACED");
        }

        @Test
        void clientSuppliedPricesAreIgnored() {
            String tampered = """
                    {"currency":"INR","paymentToken":"tok_ok","totalMinor":1,
                     "items":[{"sku":"BOOK-001","quantity":1,"unitPriceMinor":1}]}""";
            String id = orderId(place(token, UUID.randomUUID().toString(), tampered));

            assertThat(api.get("/api/v1/orders/" + id).bearer(token).send().body()).contains("\"totalMinor\":49900");
        }

        @Test
        void customerIdComesFromTheTokenNotTheBody() {
            String spoof = """
                    {"customerId":"someone-else","currency":"INR","paymentToken":"tok_ok",
                     "items":[{"sku":"PEN-010","quantity":1}]}""";
            String id = orderId(place(token, UUID.randomUUID().toString(), spoof));

            assertThat(jdbc.sql("SELECT customer_id FROM orders WHERE id = ?::uuid").param(id).query(String.class).single())
                    .isEqualTo(customer);
        }
    }

    @Nested
    class Idempotency {

        @Test
        void sameKeyAndBodyReturnsTheOriginalOrder() {
            String key = UUID.randomUUID().toString();
            var first = place(token, key, ORDER);
            var second = place(token, key, ORDER.replace("\n", " "));

            assertThat(second.statusCode()).isEqualTo(202);
            assertThat(orderId(second)).isEqualTo(orderId(first));
            assertThat(countOrders()).isEqualTo(1);
        }

        @Test
        void sameKeyWithDifferentBodyIs422() {
            String key = UUID.randomUUID().toString();
            place(token, key, ORDER);
            var res = place(token, key, ORDER.replace("\"quantity\":2", "\"quantity\":3"));

            assertThat(res.statusCode()).isEqualTo(422);
            assertProblemJson(res);
            assertThat(countOrders()).isEqualTo(1);
        }

        @Test
        void keysAreScopedPerCustomer() {
            String key = UUID.randomUUID().toString();
            String other = TestJwt.customer("customer-" + UUID.randomUUID(), AUDIENCE);

            assertThat(orderId(place(token, key, ORDER))).isNotEqualTo(orderId(place(other, key, ORDER)));
        }

        @Test
        void concurrentRetriesCreateExactlyOneOrder() throws Exception {
            String key = UUID.randomUUID().toString();
            List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                calls.add(() -> place(token, key, ORDER));
            }
            List<String> ids = new ArrayList<>();
            try (var pool = Executors.newFixedThreadPool(8)) {
                for (Future<HttpResponse<String>> f : pool.invokeAll(calls)) {
                    assertThat(f.get().statusCode()).isEqualTo(202);
                    ids.add(orderId(f.get()));
                }
            }
            assertThat(ids).containsOnly(ids.getFirst());
            assertThat(countOrders()).isEqualTo(1);
        }

        @Test
        void aRejectedRequestDoesNotBurnTheKey() {
            String key = UUID.randomUUID().toString();
            assertThat(place(token, key, ORDER.replace("BOOK-001", "NOPE-1")).statusCode()).isEqualTo(400);
            assertThat(place(token, key, ORDER).statusCode()).isEqualTo(202);
        }

        private long countOrders() {
            return jdbc.sql("SELECT count(*) FROM orders WHERE customer_id = ?").param(customer).query(Long.class).single();
        }
    }

    @Nested
    class Validation {

        private void assertBadRequest(HttpResponse<String> res, String field) {
            assertThat(res.statusCode()).as(res.body()).isEqualTo(400);
            assertProblemJson(res);
            if (field != null) {
                assertThat(res.body()).contains("\"field\":\"" + field + "\"");
            }
        }

        @Test
        void idempotencyKeyIsRequiredAndMustBeAUuid() {
            assertBadRequest(api.post("/api/v1/orders", ORDER).bearer(token).send(), null);
            assertBadRequest(place(token, "abc", ORDER), "Idempotency-Key");
        }

        @Test
        void unknownInactiveAndWrongCurrencySkusAreRejected() {
            assertBadRequest(place(token, UUID.randomUUID().toString(), ORDER.replace("BOOK-001", "NOPE-1")), "items[0].sku");
            assertBadRequest(place(token, UUID.randomUUID().toString(), ORDER.replace("BOOK-001", "RETIRED-1")), "items[0].sku");
            assertBadRequest(place(token, UUID.randomUUID().toString(), ORDER.replace("BOOK-001", "USD-ONLY")), "currency");
        }

        @Test
        void quantityAndItemCountLimitsAreEnforced() {
            assertBadRequest(place(token, UUID.randomUUID().toString(), ORDER.replace("\"quantity\":2", "\"quantity\":0")), "items[0].quantity");
            assertBadRequest(place(token, UUID.randomUUID().toString(), ORDER.replace("\"quantity\":2", "\"quantity\":101")), "items[0].quantity");
            assertBadRequest(place(token, UUID.randomUUID().toString(), "{\"currency\":\"INR\",\"paymentToken\":\"tok_ok\",\"items\":[]}"), "items");

            StringBuilder items = new StringBuilder();
            for (int i = 0; i < 21; i++) {
                items.append(i == 0 ? "" : ",").append("{\"sku\":\"S-").append(i).append("\",\"quantity\":1}");
            }
            assertBadRequest(place(token, UUID.randomUUID().toString(),
                    "{\"currency\":\"INR\",\"paymentToken\":\"tok_ok\",\"items\":[" + items + "]}"), "items");
        }

        @Test
        void duplicateSkusMalformedJsonAndMissingFieldsAreRejected() {
            assertBadRequest(place(token, UUID.randomUUID().toString(), ORDER.replace("PEN-010", "BOOK-001")), "items[1].sku");
            assertBadRequest(place(token, UUID.randomUUID().toString(), "{not json"), null);
            assertBadRequest(place(token, UUID.randomUUID().toString(), "{\"items\":[{\"sku\":\"BOOK-001\",\"quantity\":1}]}"), "currency");
        }

        @Test
        void bodiesOver16KbAreRejected() {
            String padding = "x".repeat(17 * 1024);
            String big = ORDER.replace("\"tok_ok\"", "\"tok_ok\",\"pad\":\"" + padding + "\"");
            assertBadRequest(place(token, UUID.randomUUID().toString(), big), null);
        }
    }

    @Nested
    class RateLimiting {

        @Test
        void eleventhOrderInAMinuteIs429WithRetryAfter() {
            for (int i = 0; i < 10; i++) {
                assertThat(place(token, UUID.randomUUID().toString(), ORDER).statusCode()).isEqualTo(202);
            }
            var res = place(token, UUID.randomUUID().toString(), ORDER);

            assertThat(res.statusCode()).isEqualTo(429);
            assertThat(res.headers().firstValue("Retry-After")).hasValueSatisfying(v ->
                    assertThat(Integer.parseInt(v)).isBetween(1, 60));
            assertProblemJson(res);

            String other = TestJwt.customer("customer-" + UUID.randomUUID(), AUDIENCE);
            assertThat(place(other, UUID.randomUUID().toString(), ORDER).statusCode()).isEqualTo(202);
        }
    }

    @Nested
    class Listing {

        @Test
        void pagesNewestFirstWithCursorAndFiltersByStatus() {
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                ids.add(orderId(place(token, UUID.randomUUID().toString(), ORDER)));
            }
            place(TestJwt.customer("customer-" + UUID.randomUUID(), AUDIENCE), UUID.randomUUID().toString(), ORDER);

            var page1 = api.get("/api/v1/orders?limit=2").bearer(token).send();
            assertThat(page1.statusCode()).isEqualTo(200);
            assertThat(idsIn(page1.body())).containsExactly(ids.get(4), ids.get(3));
            String cursor = cursorIn(page1.body());

            var page2 = api.get("/api/v1/orders?limit=2&cursor=" + cursor).bearer(token).send();
            assertThat(idsIn(page2.body())).containsExactly(ids.get(2), ids.get(1));

            var page3 = api.get("/api/v1/orders?limit=2&cursor=" + cursorIn(page2.body())).bearer(token).send();
            assertThat(idsIn(page3.body())).containsExactly(ids.get(0));
            assertThat(page3.body()).contains("\"nextCursor\":null");

            assertThat(idsIn(api.get("/api/v1/orders?status=PENDING&limit=50").bearer(token).send().body())).hasSize(5);
            assertThat(idsIn(api.get("/api/v1/orders?status=CONFIRMED").bearer(token).send().body())).isEmpty();
        }

        @Test
        void invalidParametersAre400() {
            assertThat(api.get("/api/v1/orders?limit=51").bearer(token).send().statusCode()).isEqualTo(400);
            assertThat(api.get("/api/v1/orders?limit=0").bearer(token).send().statusCode()).isEqualTo(400);
            assertThat(api.get("/api/v1/orders?cursor=%21%21").bearer(token).send().statusCode()).isEqualTo(400);
            assertThat(api.get("/api/v1/orders?status=SHIPPED").bearer(token).send().statusCode()).isEqualTo(400);
        }

        private List<String> idsIn(String body) {
            List<String> out = new ArrayList<>();
            Matcher m = Pattern.compile("\"orderId\":\"([0-9a-f-]{36})\"").matcher(body);
            while (m.find()) {
                out.add(m.group(1));
            }
            return out;
        }

        private String cursorIn(String body) {
            Matcher m = Pattern.compile("\"nextCursor\":\"([A-Za-z0-9_-]+)\"").matcher(body);
            assertThat(m.find()).as(body).isTrue();
            return m.group(1);
        }
    }

    @Nested
    class Catalog {

        @Test
        void adminCanUpsertAndInputIsValidated() {
            String admin = TestJwt.admin(AUDIENCE);
            var res = api.put("/admin/v1/catalog/NEW-1", "{\"unitPriceMinor\":500,\"currency\":\"INR\",\"active\":true}")
                    .bearer(admin).send();
            assertThat(res.statusCode()).isEqualTo(200);
            assertThat(res.body()).contains("\"unitPriceMinor\":500");

            assertThat(api.put("/admin/v1/catalog/NEW-1", "{\"unitPriceMinor\":0,\"currency\":\"INR\",\"active\":true}")
                    .bearer(admin).send().statusCode()).isEqualTo(400);
            assertThat(api.put("/admin/v1/catalog/NEW-1", "{\"unitPriceMinor\":5,\"currency\":\"rupees\",\"active\":true}")
                    .bearer(admin).send().statusCode()).isEqualTo(400);
        }
    }

    @Nested
    class DatabasePrivileges {

        @Test
        void runtimeUserCannotRewriteTheSagaStepLog() {
            orderId(place(token, UUID.randomUUID().toString(), ORDER));
            assertThatThrownBy(() -> jdbc.sql("UPDATE saga_step_log SET note = 'tampered'").update())
                    .rootCause().hasMessageContaining("permission denied");
            assertThatThrownBy(() -> jdbc.sql("DELETE FROM saga_step_log").update())
                    .rootCause().hasMessageContaining("permission denied");
        }

        @Test
        void runtimeUserCannotChangeTheSchema() {
            assertThatThrownBy(() -> jdbc.sql("DROP TABLE orders").update()).rootCause().hasMessageContaining("must be owner");
        }
    }
}
