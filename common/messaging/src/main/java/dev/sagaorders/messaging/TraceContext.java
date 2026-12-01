package dev.sagaorders.messaging;

import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Saves and restores the W3C {@code traceparent} across the outbox (ADR-0008). The message is
 * written in the caller's trace but sent later by the relay thread; restoring the saved
 * context there lets the OpenTelemetry agent continue the same trace into Kafka.
 * Without the agent there is no active trace, and both methods are harmless no-ops.
 */
final class TraceContext {

    static final String HEADER = "traceparent";

    private static final TextMapGetter<Map<String, String>> GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };

    private TraceContext() {
    }

    /** The current traceparent, or null when no trace is active. */
    static String current() {
        Map<String, String> carrier = new HashMap<>();
        W3CTraceContextPropagator.getInstance().inject(Context.current(), carrier, Map::put);
        return carrier.get(HEADER);
    }

    static Context restore(String traceparent) {
        if (traceparent == null) {
            return Context.root();
        }
        return W3CTraceContextPropagator.getInstance().extract(Context.root(), Map.of(HEADER, traceparent), GETTER);
    }

    static List<String> fields() {
        return List.copyOf(W3CTraceContextPropagator.getInstance().fields());
    }
}
