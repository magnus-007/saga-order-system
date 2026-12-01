package dev.sagaorders.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties("saga.messaging")
public record MessagingProperties(Relay relay, Test test, @DefaultValue("P7D") Duration retention) {

    public MessagingProperties {
        relay = relay == null ? new Relay(true, 100, Duration.ofSeconds(10)) : relay;
        test = test == null ? new Test(false) : test;
    }

    public record Relay(@DefaultValue("true") boolean enabled, @DefaultValue("100") int batchSize,
                        @DefaultValue("PT10S") Duration sendTimeout) {
    }

    /** Fault injection for the failure matrix; never set outside tests. */
    public record Test(@DefaultValue("false") boolean duplicatePublish) {
    }
}
