package dev.sagaorders.order.infrastructure.saga;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Sagas not yet finished: {@code saga_in_flight} and {@code saga_oldest_in_flight_seconds}, the
 * age of the oldest. The second backs the documented alert "a saga non-terminal for longer than
 * 10 minutes" (spec section 11); counters cannot express it. One query, reused for a second,
 * served by the partial index on non-terminal sagas. NaN when the database cannot be read.
 */
@Component
class SagaBacklogMetrics {

    private static final Logger log = LoggerFactory.getLogger(SagaBacklogMetrics.class);

    private record Snapshot(double inFlight, double oldestSeconds, Instant at) {
    }

    private final JdbcClient jdbc;
    private volatile Snapshot last = new Snapshot(Double.NaN, Double.NaN, Instant.EPOCH);

    SagaBacklogMetrics(JdbcClient jdbc, MeterRegistry meters) {
        this.jdbc = jdbc;
        Gauge.builder("saga.in.flight", this, m -> m.snapshot().inFlight())
                .description("Sagas not yet CONFIRMED or CANCELLED").register(meters);
        Gauge.builder("saga.oldest.in.flight", this, m -> m.snapshot().oldestSeconds()).baseUnit("seconds")
                .description("Age of the oldest saga not yet CONFIRMED or CANCELLED").register(meters);
    }

    private synchronized Snapshot snapshot() {
        Instant now = Instant.now();
        if (Duration.between(last.at(), now).compareTo(Duration.ofSeconds(1)) < 0) {
            return last;
        }
        try {
            last = jdbc.sql("""
                            SELECT count(*), COALESCE(extract(epoch FROM now() - min(created_at)), 0)::float8
                            FROM saga_instances WHERE state NOT IN ('CONFIRMED', 'CANCELLED')""")
                    .query((rs, n) -> new Snapshot(rs.getLong(1), rs.getDouble(2), now)).single();
        } catch (RuntimeException e) {
            log.debug("Saga backlog metrics unavailable: {}", e.toString());
            last = new Snapshot(Double.NaN, Double.NaN, now);
        }
        return last;
    }
}
