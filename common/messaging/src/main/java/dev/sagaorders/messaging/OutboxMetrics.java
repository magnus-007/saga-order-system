package dev.sagaorders.messaging;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Outbox health (spec section 11): {@code outbox_unpublished_rows}, rows waiting to be sent, and
 * {@code outbox_publish_lag_seconds}, the age of the oldest of them (0 when none wait). One
 * query, served from the partial index on unpublished rows, feeds both and is reused for a
 * second, so a scrape costs at most one small query. If the database cannot be read the gauges
 * report NaN rather than a reassuring zero.
 */
public class OutboxMetrics {

    private static final Logger log = LoggerFactory.getLogger(OutboxMetrics.class);
    private static final Duration REUSE = Duration.ofSeconds(1);

    record Snapshot(double rows, double lagSeconds, Instant at) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;
    private volatile Snapshot last = new Snapshot(Double.NaN, Double.NaN, Instant.EPOCH);

    public OutboxMetrics(JdbcClient jdbc, MeterRegistry meters, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        Gauge.builder("outbox.unpublished.rows", this, m -> m.snapshot().rows())
                .description("Outbox rows waiting to be published").register(meters);
        Gauge.builder("outbox.publish.lag", this, m -> m.snapshot().lagSeconds()).baseUnit("seconds")
                .description("Age of the oldest unpublished outbox row").register(meters);
    }

    synchronized Snapshot snapshot() {
        Instant now = clock.instant();
        if (Duration.between(last.at(), now).compareTo(REUSE) < 0) {
            return last;
        }
        try {
            last = jdbc.sql("""
                            SELECT count(*), COALESCE(extract(epoch FROM now() - min(created_at)), 0)::float8
                            FROM outbox WHERE published_at IS NULL""")
                    .query((rs, n) -> new Snapshot(rs.getLong(1), rs.getDouble(2), now)).single();
        } catch (RuntimeException e) {
            log.debug("Outbox metrics unavailable: {}", e.toString());
            last = new Snapshot(Double.NaN, Double.NaN, now);
        }
        return last;
    }
}
