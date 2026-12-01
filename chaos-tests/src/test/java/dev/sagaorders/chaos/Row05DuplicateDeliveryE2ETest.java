package dev.sagaorders.chaos;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Failure-matrix row 5, duplicate delivery. Injected by restarting the three services with
 * the test hook that publishes every outbox message twice (deploy/docker-compose.duplicate.yml).
 * Expected: no double reservation, charge or state change.
 */
class Row05DuplicateDeliveryE2ETest {

    private static final String[] SERVICES = {"order-service", "inventory-service", "payment-service"};

    @BeforeAll
    static void publishEverythingTwice() {
        List<String> args = new ArrayList<>(List.of("-f", "docker-compose.yml", "-f", "docker-compose.duplicate.yml",
                "up", "-d", "--wait", "--wait-timeout", "300"));
        args.addAll(List.of(SERVICES));
        Stack.compose(args.toArray(String[]::new));
    }

    @AfterAll
    static void restoreNormalPublishing() {
        List<String> args = new ArrayList<>(List.of("up", "-d", "--wait", "--wait-timeout", "300"));
        args.addAll(List.of(SERVICES));
        Stack.compose(args.toArray(String[]::new));
    }

    @Test
    void everyMessageDeliveredTwiceStillChangesStateOnce() throws Exception {
        String admin = Stack.adminToken();
        String customer = Stack.customerToken();
        String sku = "DUP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Stack.putCatalog(admin, sku, 10_000);
        Stack.putStock(admin, sku, 10);

        UUID orderId = Stack.placeOrder(customer, sku, 3, "tok_ok");

        assertThat(Stack.awaitTerminalStatus(customer, orderId, Duration.ofSeconds(60))).isEqualTo("CONFIRMED");

        // The fault really happened: each command and reply is on Kafka twice.
        Map<String, Integer> onKafka = Stack.await(Duration.ofSeconds(30), () -> {
            Map<String, Integer> counts = countMessages(orderId);
            return counts.getOrDefault("OrderConfirmed", 0) >= 2 ? counts : null;
        }, "duplicated messages for " + orderId + " on Kafka");
        assertThat(onKafka).containsAllEntriesOf(Map.of(
                "ReserveStock", 2, "StockReserved", 2, "ChargePayment", 2, "PaymentCharged", 2,
                "CommitStock", 2, "StockCommitted", 2, "OrderConfirmed", 2));

        // ...and every effect happened once.
        JsonNode stock = Stack.stock(admin, sku);
        assertThat(stock.get("onHand").asInt()).isEqualTo(7);
        assertThat(stock.get("reserved").asInt()).isZero();
        JsonNode payment = Stack.payment(admin, orderId);
        assertThat(payment.get("status").asString()).isEqualTo("CHARGED");
        assertThat(payment.get("amountMinor").asLong()).isEqualTo(30_000);
        assertThat(stepLog(orderId)).containsExactly("RESERVING_STOCK", "CHARGING_PAYMENT", "COMMITTING_STOCK", "CONFIRMED");
        assertThat(count("inventory", "SELECT count(*) FROM reservations WHERE order_id = ?", orderId)).isEqualTo(1);
        assertThat(count("payment", "SELECT count(*) FROM payments WHERE order_id = ?", orderId)).isEqualTo(1);
    }

    private static List<String> stepLog(UUID orderId) throws Exception {
        try (Connection c = Stack.reader("order"); PreparedStatement ps = c.prepareStatement("""
                SELECT l.to_state FROM saga_step_log l JOIN saga_instances s ON s.id = l.saga_id
                WHERE s.order_id = ? AND l.from_state IS DISTINCT FROM l.to_state ORDER BY l.id""")) {
            ps.setObject(1, orderId);
            List<String> states = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    states.add(rs.getString(1));
                }
            }
            return states;
        }
    }

    private static long count(String service, String sql, UUID orderId) throws Exception {
        try (Connection c = Stack.reader(service); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, orderId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** Reads the saga topics as the Kafka admin (SASL_SSL) and counts this order's messages by type. */
    private static Map<String, Integer> countMessages(UUID orderId) {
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
        Map<String, Integer> counts = new HashMap<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p)) {
            List<TopicPartition> partitions = new ArrayList<>();
            for (String topic : List.of("inventory.commands", "payment.commands", "order.saga-replies", "order.events")) {
                consumer.partitionsFor(topic).forEach(i -> partitions.add(new TopicPartition(topic, i.partition())));
            }
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
            while (partitions.stream().anyMatch(tp -> consumer.position(tp) < end.get(tp))) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofSeconds(1))) {
                    if (orderId.toString().equals(r.key())) {
                        String type = Stack.JSON.readTree(r.value()).get("type").asString();
                        counts.merge(type, 1, Integer::sum);
                    }
                }
            }
        }
        return counts;
    }
}
