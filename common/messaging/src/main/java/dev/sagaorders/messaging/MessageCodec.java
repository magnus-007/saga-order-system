package dev.sagaorders.messaging;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Turns envelopes into JSON and back, validating both directions against the message's JSON
 * Schema. Validating on write stops a bad message at its source, inside the business
 * transaction; validating on read keeps a bad message from ever reaching a handler.
 */
public class MessageCodec {

    private final JsonMapper json;
    private final Map<String, Schema> schemas = new HashMap<>();

    public MessageCodec(JsonMapper json) {
        this.json = json;
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
        for (String type : MessageTypes.all()) {
            try (InputStream in = MessageCodec.class.getResourceAsStream("/schemas/" + type + ".json")) {
                if (in == null) {
                    throw new IllegalStateException("Missing JSON Schema for " + type);
                }
                schemas.put(type, registry.getSchema(in));
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read JSON Schema for " + type, e);
            }
        }
    }

    /** Builds a payload node from a record or map. */
    public JsonNode payload(Object value) {
        return json.valueToTree(value);
    }

    public <T> T payload(Envelope envelope, Class<T> type) {
        return json.treeToValue(envelope.payload(), type);
    }

    public String encode(Envelope e) {
        ObjectNode node = json.createObjectNode();
        node.put("messageId", e.messageId().toString());
        node.put("type", e.type());
        node.put("schemaVersion", e.schemaVersion());
        node.put("sagaId", e.sagaId().toString());
        node.put("orderId", e.orderId().toString());
        node.put("correlationId", e.correlationId().toString());
        if (e.causationId() == null) {
            node.putNull("causationId");
        } else {
            node.put("causationId", e.causationId().toString());
        }
        node.put("occurredAt", DateTimeFormatter.ISO_INSTANT.format(e.occurredAt()));
        node.set("payload", e.payload() == null ? json.createObjectNode() : e.payload());
        List<String> errors = validate(e.type(), node);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException("Refusing to produce invalid " + e.type() + ": " + errors);
        }
        return json.writeValueAsString(node);
    }

    public Envelope decode(String text) {
        JsonNode node;
        try {
            node = json.readTree(text);
        } catch (JacksonException e) {
            throw new PoisonMessageException("Message is not valid JSON", e);
        }
        if (node == null || !node.isObject() || !node.path("type").isString()) {
            throw new PoisonMessageException("Message has no type");
        }
        String type = node.get("type").asString();
        if (!schemas.containsKey(type)) {
            throw new PoisonMessageException("Unknown message type " + type);
        }
        List<String> errors = validate(type, node);
        if (!errors.isEmpty()) {
            throw new PoisonMessageException(type + " violates its schema: " + errors);
        }
        JsonNode cause = node.get("causationId");
        return new Envelope(
                UUID.fromString(node.get("messageId").asString()), type, node.get("schemaVersion").asInt(),
                UUID.fromString(node.get("sagaId").asString()), UUID.fromString(node.get("orderId").asString()),
                UUID.fromString(node.get("correlationId").asString()),
                cause == null || cause.isNull() ? null : UUID.fromString(cause.asString()),
                Instant.parse(node.get("occurredAt").asString()), node.get("payload"));
    }

    List<String> validate(String type, JsonNode node) {
        return schemas.get(type).validate(node).stream()
                .map(Error::toString)
                .collect(Collectors.toList());
    }
}
