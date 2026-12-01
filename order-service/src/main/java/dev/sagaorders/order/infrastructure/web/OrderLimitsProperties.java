package dev.sagaorders.order.infrastructure.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("saga.orders")
public record OrderLimitsProperties(int maxBodyBytes, int rateLimitPerMinute) {
}
