package dev.sagaorders.chaos;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Reads saga topics from the beginning as the Kafka admin (SASL_SSL) to see what was really sent. */
final class KafkaProbe {

    static final List<String> SAGA_TOPICS =
            List.of("inventory.commands", "payment.commands", "order.saga-replies", "order.events");
    static final List<String> DEAD_LETTER_TOPICS =
            List.of("inventory.commands.dlq", "payment.commands.dlq", "order.saga-replies.dlq");

    record Message(String topic, String type, UUID messageId, UUID orderId) {
    }

    private KafkaProbe() {
    }

    /** Every message on {@code topics} whose key is one of {@code orderIds}. */
    static List<Message> messages(Collection<String> topics, Collection<UUID> orderIds) {
        Set<String> keys = orderIds.stream().map(UUID::toString).collect(Collectors.toSet());
        List<Message> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(adminConsumer())) {
            List<TopicPartition> partitions = new ArrayList<>();
            for (String topic : topics) {
                consumer.partitionsFor(topic).forEach(i -> partitions.add(new TopicPartition(topic, i.partition())));
            }
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
            while (partitions.stream().anyMatch(tp -> consumer.position(tp) < end.get(tp))) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofSeconds(1))) {
                    if (r.key() != null && keys.contains(r.key())) {
                        found.add(parse(r));
                    }
                }
            }
        }
        return found;
    }

    /** Dead-lettered messages for these orders (the value may be unparsable; the key is the orderId). */
    static List<Message> deadLetters(Collection<UUID> orderIds) {
        return messages(DEAD_LETTER_TOPICS, orderIds);
    }

    private static Message parse(ConsumerRecord<String, String> r) {
        try {
            JsonNode env = Stack.JSON.readTree(r.value());
            return new Message(r.topic(), env.path("type").asString(), UUID.fromString(env.path("messageId").asString()),
                    UUID.fromString(r.key()));
        } catch (RuntimeException e) {
            return new Message(r.topic(), "<unparsable>", null, UUID.fromString(r.key()));
        }
    }

    private static Properties adminConsumer() {
        Properties p = new Properties();
        p.put("bootstrap.servers", "localhost:9094");
        p.put("security.protocol", "SASL_SSL");
        p.put("sasl.mechanism", "SCRAM-SHA-512");
        p.put("sasl.jaas.config", "org.apache.kafka.common.security.scram.ScramLoginModule required username=\"admin\" password=\""
                + Stack.env().get("KAFKA_ADMIN_PASSWORD") + "\";");
        p.put("ssl.truststore.type", "PEM");
        p.put("ssl.truststore.location", Stack.CA.toString());
        p.put("key.deserializer", StringDeserializer.class.getName());
        p.put("value.deserializer", StringDeserializer.class.getName());
        p.put("enable.auto.commit", "false");
        return p;
    }
}
