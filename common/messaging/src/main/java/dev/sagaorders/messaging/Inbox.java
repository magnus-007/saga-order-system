package dev.sagaorders.messaging;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/** The processed_messages table: remembers which message ids this service has handled. */
public class Inbox {

    private final JdbcClient jdbc;

    public Inbox(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** True the first time a message id is seen; false for a redelivery. Same transaction as the handler. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean firstDelivery(UUID messageId) {
        return jdbc.sql("INSERT INTO processed_messages (message_id) VALUES (:id) ON CONFLICT DO NOTHING")
                .param("id", messageId)
                .update() == 1;
    }
}
