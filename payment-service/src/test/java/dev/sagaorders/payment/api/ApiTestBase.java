package dev.sagaorders.payment.api;

import dev.sagaorders.websecurity.JwtSecurityProperties;
import dev.sagaorders.websecurity.KeycloakJwt;
import dev.sagaorders.testsupport.ApiClient;
import dev.sagaorders.testsupport.ServicePostgres;
import dev.sagaorders.testsupport.TestJwt;
import dev.sagaorders.testsupport.TestTls;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Boots payment-service on a random HTTPS port against TLS Postgres. Only the JWT key source is
 * swapped (test public key instead of Keycloak's JWK set); validators are the production ones.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(ApiTestBase.TestKeys.class)
public abstract class ApiTestBase {

    public static final String AUDIENCE = "payment-api";

    @LocalServerPort
    protected int port;

    protected ApiClient api;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        ServicePostgres.register(registry, "payment");
        TestTls.register(registry);
        registry.add("saga.security.issuer", () -> TestJwt.ISSUER);
        // No broker in service tests: listeners and relay stay off; handlers are called directly.
        registry.add("spring.kafka.listener.auto-startup", () -> "false");
        registry.add("saga.messaging.relay.enabled", () -> "false");
        registry.add("TLS_STORE_PASSWORD", () -> "unused-in-tests");
        registry.add("KAFKA_PAYMENT_SERVICE_PASSWORD", () -> "unused-in-tests");
        registry.add("management.server.port", () -> "0");
        registry.add("saga.payment.slow-delay", () -> "PT0.2S");
    }

    @BeforeEach
    void client() {
        api = new ApiClient(port);
    }

    @TestConfiguration
    static class TestKeys {
        @Bean
        @Primary
        JwtDecoder testJwtDecoder(JwtSecurityProperties props) {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(TestJwt.publicKey()).build();
            decoder.setJwtValidator(KeycloakJwt.validator(props));
            return decoder;
        }
    }
}
