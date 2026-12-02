package dev.sagaorders.messaging;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Restarts a listener whose consumer has been left without partitions (ADR-0013).
 *
 * <p>Seen under overload: the single broker missed its own controller heartbeat, was fenced
 * and lost leadership of its partitions, including the consumer-group coordinators. The
 * coordinator came back with stale group state, and inventory-service's consumer stayed out of
 * its group for good: the process ran, polled, and received nothing. Every saga waiting on
 * inventory stalled until the service was restarted.
 *
 * <p>Each service runs one instance, so a running listener with no partitions for longer than
 * a rebalance should take is stuck. The watchdog then stops and starts the container, which
 * closes the consumer and joins the group with a new one, as a restart would. Offsets are
 * committed only after handling and the inbox absorbs redeliveries, so a restart is always
 * safe. With several instances per service a member can legitimately hold nothing; raise
 * {@code saga.messaging.consumer-watchdog.unassigned-for} or turn the watchdog off then.
 */
public class ConsumerWatchdog {

    private static final Logger log = LoggerFactory.getLogger(ConsumerWatchdog.class);

    private final ObjectProvider<KafkaListenerEndpointRegistry> registry;
    private final Duration unassignedFor;
    private final Clock clock;
    private final MeterRegistry meters;
    private final Map<String, Instant> emptySince = new ConcurrentHashMap<>();
    private final Map<String, Boolean> gauged = new ConcurrentHashMap<>();

    public ConsumerWatchdog(ObjectProvider<KafkaListenerEndpointRegistry> registry, Duration unassignedFor, Clock clock,
                            MeterRegistry meters) {
        this.registry = registry;
        this.unassignedFor = unassignedFor;
        this.clock = clock;
        this.meters = meters;
    }

    @Scheduled(fixedDelayString = "${saga.messaging.consumer-watchdog.interval:PT10S}")
    public void check() {
        KafkaListenerEndpointRegistry listeners = registry.getIfAvailable();
        if (listeners == null) {
            return;
        }
        for (MessageListenerContainer container : listeners.getListenerContainers()) {
            String id = container.getListenerId();
            gauged.computeIfAbsent(id, k -> {
                Gauge.builder("kafka.listener.assigned.partitions", container, ConsumerWatchdog::assigned)
                        .tag("listener", k).description("Partitions currently assigned to the listener")
                        .register(meters);
                return true;
            });
            if (!container.isRunning() || assigned(container) > 0) {
                emptySince.remove(id);
                continue;
            }
            Instant since = emptySince.computeIfAbsent(id, k -> clock.instant());
            Duration empty = Duration.between(since, clock.instant());
            if (empty.compareTo(unassignedFor) >= 0) {
                log.warn("Listener {} has had no partitions for {}; restarting its consumer", id, empty);
                emptySince.remove(id);
                container.stop();
                container.start();
            }
        }
    }

    private static double assigned(MessageListenerContainer container) {
        Collection<TopicPartition> partitions = container.getAssignedPartitions();
        return partitions == null ? 0 : partitions.size();
    }
}
