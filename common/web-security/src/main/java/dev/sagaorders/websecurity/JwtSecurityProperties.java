package dev.sagaorders.websecurity;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where tokens come from and who they must be for. Bound from saga.security.*.
 * {@code jwkSslBundle} names the SSL bundle that trusts Keycloak's certificate (the dev CA);
 * when unset the JVM's default trust store is used.
 */
@ConfigurationProperties("saga.security")
public record JwtSecurityProperties(String issuer, String jwkSetUri, String audience, String jwkSslBundle) {
}
