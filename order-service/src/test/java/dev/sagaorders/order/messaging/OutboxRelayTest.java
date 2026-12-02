package dev.sagaorders.order.messaging;

import dev.sagaorders.messaging.Envelope;
import dev.sagaorders.messaging.MessageCodec;
import dev.sagaorders.messaging.MessageTypes;
import dev.sagaorders.messaging.MessagingProperties;
import dev.sagaorders.messaging.OutboxRelay;
import dev.sagaorders.messaging.OutboxWriter;
import dev.sagaorders.order.api.ApiTestBase;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The relay against real Postgres and a fake broker. */
class OutboxRelayTest extends ApiTestBase {

    @Autowired
    JdbcClient jdbc;
    @Autowired
    TransactionTemplate tx;
    @Autowired
    OutboxWriter writer;
    @Autowired
    MessageCodec codec;

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);

    @BeforeEach
    void clearOutbox() {
        jdbc.sql("UPDATE outbox SET published_at = now() WHERE published_at IS NULL").update();
    }

    private OutboxRelay relay(boolean duplicate) {
        return new OutboxRelay(jdbc, kafka, tx, new MessagingProperties(
                new MessagingProperties.Relay(true, 100, Duration.ofSeconds(5)),
                new MessagingProperties.Test(duplicate, ""), Duration.ofDays(7)));
    }

    private UUID write(UUID orderId) {
        Envelope e = Envelope.create(MessageTypes.COMMIT_STOCK, UUID.randomUUID(), orderId, null, codec.payload(Map.of()));
        tx.executeWithoutResult(s -> writer.write(e));
        return e.messageId();
    }

    @SuppressWarnings("unchecked")
    private void brokerAcks() {
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
    }

    private int publish(boolean duplicate) {
        Integer n = tx.execute(s -> relay(duplicate).publishBatch());
        return n == null ? 0 : n;
    }

    private boolean published(UUID id) {
        return jdbc.sql("SELECT published_at IS NOT NULL FROM outbox WHERE id = ?").param(id).query(Boolean.class).single();
    }

    @Test
    @SuppressWarnings("unchecked")
    void publishesInOrderKeyedByOrderAndMarksRowsPublished() {
        brokerAcks();
        UUID order = UUID.randomUUID();
        UUID first = write(order);
        UUID second = write(order);

        assertThat(publish(false)).isEqualTo(2);

        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka, atLeastOnce()).send(sent.capture());
        assertThat(sent.getAllValues()).extracting(ProducerRecord::topic).containsOnly("inventory.commands");
        assertThat(sent.getAllValues()).extracting(ProducerRecord::key).containsOnly(order.toString());
        assertThat(sent.getAllValues()).extracting(r -> codec.decode(r.value()).messageId()).containsExactly(first, second);
        assertThat(published(first)).isTrue();
        assertThat(published(second)).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFailedSendStopsTheBatchAndIsRetriedLater() {
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));
        UUID first = write(UUID.randomUUID());
        UUID second = write(UUID.randomUUID());

        assertThat(publish(false)).isZero();
        assertThat(published(first)).isFalse();
        assertThat(published(second)).isFalse();
        assertThat(jdbc.sql("SELECT attempts FROM outbox WHERE id = ?").param(first).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT attempts FROM outbox WHERE id = ?").param(second).query(Integer.class).single()).isZero();

        brokerAcks();
        assertThat(publish(false)).isEqualTo(2);
        assertThat(published(first)).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theBatchIsSentAtOnceAndMarkedPublishedUpToTheFirstFailure() {
        UUID first = write(UUID.randomUUID());
        UUID second = write(UUID.randomUUID());
        UUID third = write(UUID.randomUUID());
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("not enough replicas")))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        assertThat(publish(false)).isOne();

        verify(kafka, times(3)).send(any(ProducerRecord.class)); // all handed over before any wait
        assertThat(published(first)).isTrue();
        assertThat(published(second)).isFalse();
        assertThat(published(third)).as("never overtakes the failed row; re-sent next cycle").isFalse();
        assertThat(jdbc.sql("SELECT attempts FROM outbox WHERE id = ?").param(second).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT attempts FROM outbox WHERE id = ?").param(third).query(Integer.class).single()).isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void duplicateHookSendsEveryMessageTwice() {
        brokerAcks();
        write(UUID.randomUUID());

        publish(true);

        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka, atLeastOnce()).send(sent.capture());
        List<String> values = sent.getAllValues().stream().map(ProducerRecord::value).toList();
        assertThat(values).hasSize(2).containsOnly(values.getFirst());
    }
}
