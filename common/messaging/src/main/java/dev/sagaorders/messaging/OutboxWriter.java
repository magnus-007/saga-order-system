package dev.sagaorders.messaging;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes outgoing messages to the outbox table in the caller's transaction (spec section 9):
 * the business change and its messages commit or roll back together. Nothing is sent to Kafka
 * here; {@link OutboxRelay} does that after commit.
 */
public class OutboxWriter {

    private final JdbcClient jdbc;
    private final MessageCodec codec;

    public OutboxWriter(JdbcClient jdbc, MessageCodec codec) {
        this.jdbc = jdbc;
        this.codec = codec;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void write(Envelope envelope) {
        jdbc.sql("""
                        INSERT INTO outbox (id, topic, message_key, payload, trace_parent)
                        VALUES (:id, :topic, :key, CAST(:payload AS JSONB), :trace)""")
                .param("id", envelope.messageId())
                .param("topic", envelope.topic())
                // Keyed by order: every message for one order lands on one partition, in order.
                .param("key", envelope.orderId().toString())
                .param("payload", codec.encode(envelope))
                .param("trace", TraceContext.current())
                .update();
    }

    /**
     * Publishes the latest {@code type} message for {@code messageKey} again, with its original
     * messageId, so consumers deduplicate it (spec section 9, "a re-sent command keeps its
     * original messageId"). Returns false when no such row exists any more.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean republish(String messageKey, String type) {
        return jdbc.sql("""
                        UPDATE outbox SET published_at = NULL
                        WHERE id = (SELECT id FROM outbox
                                    WHERE message_key = :key AND payload->>'type' = :type
                                    ORDER BY created_at DESC, id DESC LIMIT 1)""")
                .param("key", messageKey)
                .param("type", type)
                .update() == 1;
    }
}
