package dev.sagaorders.websecurity;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Where tokens come from and who they must be for. Bound from saga.security.*. */
@ConfigurationProperties("saga.security")
public record JwtSecurityProperties(String issuer, String jwkSetUri, String audience) {
}
