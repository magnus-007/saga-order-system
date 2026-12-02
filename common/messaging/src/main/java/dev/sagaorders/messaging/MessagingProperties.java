package dev.sagaorders.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

@ConfigurationProperties("saga.messaging")
public record MessagingProperties(Relay relay, Test test, @DefaultValue("P7D") Duration retention) {

    public MessagingProperties {
        relay = relay == null ? new Relay(true, 100, Duration.ofSeconds(10)) : relay;
        test = test == null ? new Test(false, "") : test;
    }

    public record Relay(@DefaultValue("true") boolean enabled, @DefaultValue("100") int batchSize,
                        @DefaultValue("PT10S") Duration sendTimeout) {
    }

    /**
     * Fault injection for the failure matrix; never set outside tests.
     *
     * @param duplicatePublish  row 5: the relay sends every message twice
     * @param crashBeforeAck    row 7: comma-separated message types after whose first handling the
     *                          process halts, between the database commit and the Kafka offset
     *                          commit. A plain string because it arrives as one environment variable.
     */
    public record Test(@DefaultValue("false") boolean duplicatePublish, @DefaultValue("") String crashBeforeAck) {

        public Set<String> crashBeforeAckTypes() {
            return crashBeforeAck == null ? Set.of() : Arrays.stream(crashBeforeAck.split(","))
                    .map(String::strip).filter(t -> !t.isEmpty()).collect(Collectors.toUnmodifiableSet());
        }
    }
}
