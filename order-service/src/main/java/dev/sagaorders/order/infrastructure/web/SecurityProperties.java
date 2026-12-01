package dev.sagaorders.order.infrastructure.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("saga.security")
public record SecurityProperties(String issuer, String jwkSetUri, String audience) {
}
