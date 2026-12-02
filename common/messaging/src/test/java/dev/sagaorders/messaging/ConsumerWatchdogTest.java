package dev.sagaorders.messaging;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConsumerWatchdogTest {

    private final MessageListenerContainer container = mock(MessageListenerContainer.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private Instant now = Instant.parse("2026-12-02T10:00:00Z");

    private ConsumerWatchdog watchdog() {
        KafkaListenerEndpointRegistry registry = mock(KafkaListenerEndpointRegistry.class);
        when(registry.getListenerContainers()).thenReturn(List.of(container));
        @SuppressWarnings("unchecked")
        ObjectProvider<KafkaListenerEndpointRegistry> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(registry);
        Clock clock = new Clock() {
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            public Instant instant() {
                return now;
            }
        };
        when(container.getListenerId()).thenReturn("inventory-commands");
        when(container.isRunning()).thenReturn(true);
        return new ConsumerWatchdog(provider, Duration.ofSeconds(60), clock, meters);
    }

    @Test
    void restartsAListenerLeftWithoutPartitions() {
        ConsumerWatchdog watchdog = watchdog();
        when(container.getAssignedPartitions()).thenReturn(List.of());

        watchdog.check();
        now = now.plusSeconds(59);
        watchdog.check();
        verify(container, never()).stop();

        now = now.plusSeconds(1);
        watchdog.check();
        verify(container).stop();
        verify(container).start();
        assertThat(meters.get("kafka.listener.assigned.partitions").tag("listener", "inventory-commands").gauge().value())
                .isZero();
    }

    @Test
    void leavesAListenerThatGetsItsPartitionsBackAlone() {
        ConsumerWatchdog watchdog = watchdog();
        when(container.getAssignedPartitions()).thenReturn(List.of());
        watchdog.check();
        now = now.plusSeconds(30);
        when(container.getAssignedPartitions()).thenReturn(List.of(new TopicPartition("inventory.commands", 0)));
        watchdog.check(); // a normal rebalance: partitions came back, the clock resets

        when(container.getAssignedPartitions()).thenReturn(List.of());
        now = now.plusSeconds(45);
        watchdog.check();
        now = now.plusSeconds(45);
        watchdog.check();

        verify(container, never()).stop();
    }

    @Test
    void ignoresAStoppedListener() {
        ConsumerWatchdog watchdog = watchdog();
        when(container.isRunning()).thenReturn(false);
        watchdog.check();
        now = now.plusSeconds(600);
        watchdog.check();

        verify(container, never()).stop();
    }
}
