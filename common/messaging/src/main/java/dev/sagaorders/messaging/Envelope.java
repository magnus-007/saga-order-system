package dev.sagaorders.messaging;

import com.fasterxml.uuid.Generators;
import com.fasterxml.uuid.impl.TimeBasedEpochGenerator;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * The wrapper every saga message travels in (spec section 7). {@code correlationId} equals
 * {@code sagaId}; {@code causationId} is the message that caused this one (null for the first
 * command). A re-sent command keeps its original {@code messageId} so consumers deduplicate it.
 */
public record Envelope(UUID messageId, String type, int schemaVersion, UUID sagaId, UUID orderId,
                       UUID correlationId, UUID causationId, Instant occurredAt, JsonNode payload) {

    public static final int SCHEMA_VERSION = 1;

    private static final TimeBasedEpochGenerator IDS = Generators.timeBasedEpochGenerator();

    /** A new message caused by {@code cause} (null for a saga's first command). */
    public static Envelope create(String type, UUID sagaId, UUID orderId, UUID cause, JsonNode payload) {
        return new Envelope(IDS.generate(), type, SCHEMA_VERSION, sagaId, orderId, sagaId, cause,
                Instant.now().truncatedTo(ChronoUnit.MILLIS), payload);
    }

    /** A reply to {@code request}: same saga, caused by the request. */
    public static Envelope replyTo(Envelope request, String type, JsonNode payload) {
        return create(type, request.sagaId(), request.orderId(), request.messageId(), payload);
    }

    public String topic() {
        return MessageTypes.topicOf(type);
    }

    @Override
    public String toString() {
        // The payload may hold a payment token; logs get identifiers only (spec section 7).
        return "Envelope[" + type + " messageId=" + messageId + " orderId=" + orderId + " sagaId=" + sagaId + "]";
    }
}
