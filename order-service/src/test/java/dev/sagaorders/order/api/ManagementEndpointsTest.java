package dev.sagaorders.order.api;

import org.junit.jupiter.api.Test;
import dev.sagaorders.testsupport.TestTls;
import org.springframework.boot.test.web.server.LocalManagementPort;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/** ADR-0009: health and metrics only on the internal management port (HTTPS), nothing else. */
class ManagementEndpointsTest extends ApiTestBase {

    @LocalManagementPort
    int managementPort;

    private int get(String path) throws Exception {
        return TestTls.httpClient()
                .send(HttpRequest.newBuilder(URI.create("https://localhost:" + managementPort + path)).build(),
                        HttpResponse.BodyHandlers.discarding())
                .statusCode();
    }

    @Test
    void healthAndPrometheusAnswerOnTheManagementPort() throws Exception {
        assertThat(get("/actuator/health")).isEqualTo(200);
        assertThat(get("/actuator/health/readiness")).isEqualTo(200);
        assertThat(get("/actuator/prometheus")).isEqualTo(200);
    }

    @Test
    void everythingElseIsRefused() throws Exception {
        assertThat(get("/actuator/env")).isIn(403, 404);
        assertThat(get("/actuator/beans")).isIn(403, 404);
        assertThat(get("/api/v1/orders")).isIn(403, 404);
    }

    @Test
    void theApiPortDoesNotServeActuator() {
        assertThat(api.get("/actuator/health").send().statusCode()).isIn(401, 403);
    }
}
