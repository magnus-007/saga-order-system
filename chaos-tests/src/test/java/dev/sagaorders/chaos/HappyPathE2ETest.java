package dev.sagaorders.chaos;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * M2 acceptance: an order placed through the public API is reserved, charged and committed
 * across three services over Kafka, and one trace in Jaeger spans all three.
 */
@ExtendWith(InvariantsHold.class)
class HappyPathE2ETest {

    @org.junit.jupiter.api.BeforeAll
    static void testProfile() {
        Stack.ensure(Stack.Profile.TEST);
    }

    @Test
    void anOrderIsConfirmedAcrossAllThreeServicesInOneTrace() throws Exception {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "E2E-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 12_500);
        Stack.putStock(admin, sku, 5);

        UUID orderId = Stack.placeOrder(customer, sku, 2, "tok_ok");

        assertThat(Stack.awaitTerminalStatus(customer, orderId, Duration.ofSeconds(60))).isEqualTo("CONFIRMED");
        JsonNode stock = Stack.stock(admin, sku);
        assertThat(stock.get("onHand").asInt()).isEqualTo(3);
        assertThat(stock.get("reserved").asInt()).isZero();
        JsonNode payment = Stack.payment(admin, orderId);
        assertThat(payment.get("status").asString()).isEqualTo("CHARGED");
        assertThat(payment.get("amountMinor").asLong()).isEqualTo(25_000);

        String traceId = traceIdOf(orderId);
        Set<String> services = Stack.await(Duration.ofSeconds(60), () -> {
            Set<String> s = servicesInTrace(traceId);
            return s.size() == 3 ? s : null;
        }, "trace " + traceId + " to contain all three services");
        assertThat(services).containsExactlyInAnyOrder("order-service", "inventory-service", "payment-service");
    }

    /** The trace the order's first message was written in (ADR-0008 stores it with the row). */
    private static String traceIdOf(UUID orderId) throws Exception {
        try (Connection c = Stack.reader("order");
             PreparedStatement ps = c.prepareStatement(
                     "SELECT trace_parent FROM outbox WHERE message_key = ? AND payload->>'type' = 'ReserveStock'")) {
            ps.setString(1, orderId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).as("ReserveStock outbox row").isTrue();
                String traceparent = rs.getString(1);
                assertThat(traceparent).as("traceparent stored with the outbox row").isNotNull();
                return traceparent.split("-")[1];
            }
        }
    }

    private static Set<String> servicesInTrace(String traceId) {
        try {
            HttpResponse<String> res = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://localhost:16686/api/v3/traces/" + traceId)).build(),
                    HttpResponse.BodyHandlers.ofString());
            Set<String> services = new HashSet<>();
            if (res.statusCode() != 200) {
                return services;
            }
            for (JsonNode rs : Stack.JSON.readTree(res.body()).path("result").path("resourceSpans")) {
                for (JsonNode attr : rs.path("resource").path("attributes")) {
                    if ("service.name".equals(attr.path("key").asString())) {
                        services.add(attr.path("value").path("stringValue").asString());
                    }
                }
            }
            return services;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
