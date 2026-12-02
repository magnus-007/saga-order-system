package dev.sagaorders.order.infrastructure.persistence;

import dev.sagaorders.order.application.SagaRecord;
import dev.sagaorders.order.application.SagaRepository;
import dev.sagaorders.order.domain.SagaState;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcSagaRepository implements SagaRepository {

    private static final RowMapper<SagaRecord> ROW = (rs, n) -> new SagaRecord(
            rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class),
            SagaState.valueOf(rs.getString("state")), rs.getInt("attempt"), rs.getLong("version"));

    private static final String TERMINAL = "('CONFIRMED','CANCELLED')";

    private final JdbcClient jdbc;

    JdbcSagaRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(UUID sagaId, UUID orderId, SagaState state, Duration timeout, String note) {
        jdbc.sql("""
                        INSERT INTO saga_instances (id, order_id, state, deadline_at)
                        VALUES (:id, :orderId, :state, now() + make_interval(secs => :secs))""")
                .param("id", sagaId).param("orderId", orderId).param("state", state.name())
                .param("secs", seconds(timeout))
                .update();
        appendLog(sagaId, null, state, null, note);
    }

    @Override
    public Optional<SagaRecord> findByOrderId(UUID orderId) {
        return jdbc.sql("SELECT id, order_id, state, attempt, version FROM saga_instances WHERE order_id = :orderId")
                .param("orderId", orderId).query(ROW).optional();
    }

    @Override
    public List<UUID> dueSagaIds(int limit) {
        return jdbc.sql("SELECT id FROM saga_instances WHERE deadline_at <= now() AND state NOT IN " + TERMINAL
                        + " ORDER BY deadline_at LIMIT :limit")
                .param("limit", limit).query(UUID.class).list();
    }

    @Override
    public Optional<SagaRecord> lockIfDue(UUID sagaId) {
        // SKIP LOCKED: a saga being handled elsewhere (a reply, another sweeper) is left alone.
        return jdbc.sql("SELECT id, order_id, state, attempt, version FROM saga_instances WHERE id = :id"
                        + " AND deadline_at <= now() AND state NOT IN " + TERMINAL + " FOR UPDATE SKIP LOCKED")
                .param("id", sagaId).query(ROW).optional();
    }

    @Override
    public Duration moveTo(SagaRecord saga, SagaState to, Duration timeout, UUID triggerMessageId, String note) {
        // RETURNING the saga's age on the database clock, for saga_duration_seconds.
        Optional<Double> ageSeconds = jdbc.sql("""
                        UPDATE saga_instances
                        SET state = :to, attempt = 0, updated_at = now(), version = version + 1,
                            deadline_at = CASE WHEN CAST(:secs AS DOUBLE PRECISION) IS NULL THEN NULL
                                               ELSE now() + make_interval(secs => CAST(:secs AS DOUBLE PRECISION)) END
                        WHERE id = :id AND version = :version
                        RETURNING extract(epoch FROM now() - created_at)::float8""")
                .param("to", to.name())
                .param("secs", to.isTerminal() ? null : seconds(timeout))
                .param("id", saga.id()).param("version", saga.version())
                .query(Double.class).optional();
        requireUpdated(ageSeconds.isPresent() ? 1 : 0, saga);
        appendLog(saga.id(), saga.state(), to, triggerMessageId, note);
        return Duration.ofNanos(Math.round(ageSeconds.get() * 1e9));
    }

    @Override
    public void rescheduled(SagaRecord saga, Duration nextDeadlineIn, String note) {
        int updated = jdbc.sql("""
                        UPDATE saga_instances
                        SET attempt = attempt + 1, updated_at = now(), version = version + 1,
                            deadline_at = now() + make_interval(secs => :secs)
                        WHERE id = :id AND version = :version""")
                .param("secs", seconds(nextDeadlineIn))
                .param("id", saga.id()).param("version", saga.version())
                .update();
        requireUpdated(updated, saga);
        appendLog(saga.id(), saga.state(), saga.state(), null, note);
    }

    @Override
    public void log(SagaRecord saga, UUID triggerMessageId, String note) {
        appendLog(saga.id(), saga.state(), saga.state(), triggerMessageId, note);
    }

    @Override
    public Optional<SagaDetails> details(UUID orderId) {
        record Head(UUID id, UUID orderId, SagaState state, Instant deadlineAt, int attempt, Instant createdAt,
                    Instant updatedAt) {
        }
        return jdbc.sql("""
                        SELECT id, order_id, state, deadline_at, attempt, created_at, updated_at
                        FROM saga_instances WHERE order_id = :orderId""")
                .param("orderId", orderId)
                .query((rs, n) -> new Head(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        SagaState.valueOf(rs.getString(3)), instant(rs.getTimestamp(4)), rs.getInt(5),
                        instant(rs.getTimestamp(6)), instant(rs.getTimestamp(7))))
                .optional()
                .map(h -> new SagaDetails(h.id(), h.orderId(), h.state(), h.deadlineAt(), h.attempt(), h.createdAt(),
                        h.updatedAt(), jdbc.sql("""
                                        SELECT from_state, to_state, trigger_message_id, note, at
                                        FROM saga_step_log WHERE saga_id = :id ORDER BY id""")
                        .param("id", h.id())
                        .query((rs, n) -> new Step(
                                rs.getString(1) == null ? null : SagaState.valueOf(rs.getString(1)),
                                SagaState.valueOf(rs.getString(2)), rs.getObject(3, UUID.class), rs.getString(4),
                                instant(rs.getTimestamp(5))))
                        .list()));
    }

    private void appendLog(UUID sagaId, SagaState from, SagaState to, UUID trigger, String note) {
        jdbc.sql("""
                        INSERT INTO saga_step_log (saga_id, from_state, to_state, trigger_message_id, note)
                        VALUES (:sagaId, :from, :to, :trigger, :note)""")
                .param("sagaId", sagaId).param("from", from == null ? null : from.name()).param("to", to.name())
                .param("trigger", trigger).param("note", note)
                .update();
    }

    private static void requireUpdated(int updated, SagaRecord saga) {
        if (updated != 1) {
            // Another writer moved the saga after we read it: fail so the caller retries on fresh state.
            throw new OptimisticLockingFailureException("Saga " + saga.id() + " changed concurrently");
        }
    }

    private static double seconds(Duration d) {
        return d.toMillis() / 1000.0;
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
