package dev.sagaorders.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.databind.json.JsonMapper;

/** Wires the messaging building blocks into any service that has this module on its classpath. */
@AutoConfiguration
@EnableScheduling
@EnableConfigurationProperties(MessagingProperties.class)
public class MessagingAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(MessagingAutoConfiguration.class);

    @Bean
    MessageCodec messageCodec(JsonMapper json) {
        return new MessageCodec(json);
    }

    @Bean
    OutboxWriter outboxWriter(JdbcClient jdbc, MessageCodec codec) {
        return new OutboxWriter(jdbc, codec);
    }

    @Bean
    OutboxRelay outboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, TransactionTemplate tx,
                            MessagingProperties props) {
        return new OutboxRelay(jdbc, kafka, tx, props);
    }

    @Bean
    OutboxMetrics outboxMetrics(JdbcClient jdbc, ObjectProvider<MeterRegistry> meters) {
        return new OutboxMetrics(jdbc, meters.getIfAvailable(SimpleMeterRegistry::new), java.time.Clock.systemUTC());
    }

    /** Restarts a listener stranded without partitions (ADR-0013). On unless turned off. */
    @Bean
    @ConditionalOnProperty(name = "saga.messaging.consumer-watchdog.enabled", matchIfMissing = true)
    ConsumerWatchdog consumerWatchdog(ObjectProvider<KafkaListenerEndpointRegistry> registry,
                                      ObjectProvider<MeterRegistry> meters,
                                      @Value("${saga.messaging.consumer-watchdog.unassigned-for:PT60S}") java.time.Duration unassignedFor) {
        return new ConsumerWatchdog(registry, unassignedFor, java.time.Clock.systemUTC(),
                meters.getIfAvailable(SimpleMeterRegistry::new));
    }

    @Bean
    Inbox inbox(JdbcClient jdbc) {
        return new Inbox(jdbc);
    }

    @Bean
    InboundProcessor inboundProcessor(MessageCodec codec, Inbox inbox, TransactionTemplate tx,
                                      ObjectProvider<MeterRegistry> meters, MessagingProperties props) {
        return new InboundProcessor(codec, inbox, tx, meters.getIfAvailable(SimpleMeterRegistry::new), props);
    }

    /**
     * Spec section 9 as amended by ADR-0012. Transient errors (database unreachable, lock or
     * version conflict; see {@link TransientErrors}) retry with exponential backoff capped at
     * 30 s until they succeed, holding the partition, and never reach the DLQ. Other errors
     * retry 3 attempts in all, then go to {@code <topic>.dlq}. Poison messages go to the DLQ at
     * once with the error in headers. Every DLQ message raises {@code dlq_messages_total}. Boot
     * plugs this bean into the listener containers.
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka, ObjectProvider<MeterRegistry> meters) {
        MeterRegistry registry = meters.getIfAvailable(SimpleMeterRegistry::new);
        DeadLetterPublishingRecoverer toDlq = new DeadLetterPublishingRecoverer(kafka,
                (record, ex) -> new TopicPartition(Topics.deadLetter(record.topic()), record.partition()));
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(2);
        backOff.setInitialInterval(500);
        backOff.setMultiplier(2.0);
        DefaultErrorHandler handler = new DefaultErrorHandler((record, ex) -> {
            log.error("Sending {}-{}@{} to the dead-letter topic: {}", record.topic(), record.partition(),
                    record.offset(), rootMessage(ex));
            toDlq.accept(record, ex);
            Counter.builder("dlq.messages").tag("topic", record.topic())
                    .description("Messages sent to a dead-letter topic").register(registry).increment();
        }, backOff);
        handler.addNotRetryableExceptions(PoisonMessageException.class);
        handler.setBackOffFunction((record, ex) -> TransientErrors.isTransient(ex) ? untilItWorks() : null);
        return handler;
    }

    /** Unbounded attempts: 0.5 s, 1 s, 2 s, ... capped at 30 s (well under max.poll.interval.ms). */
    static BackOff untilItWorks() {
        ExponentialBackOff backOff = new ExponentialBackOff(500, 2.0);
        backOff.setMaxInterval(30_000);
        return backOff;
    }

    private static String rootMessage(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }
}
