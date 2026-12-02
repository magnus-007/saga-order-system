package dev.sagaorders.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Set;
import java.util.function.Consumer;

/**
 * The idempotent-consumer recipe from spec section 9, in one place:
 * decode and validate (a poison message goes to the DLQ), then in one local transaction
 * insert the message id into processed_messages and, only if it is new, run the handler
 * (which writes its business change and any reply to the outbox); commit; then acknowledge
 * the Kafka offset. A crash between commit and acknowledgement causes a redelivery, which the
 * inbox absorbs.
 */
public class InboundProcessor {

    private static final Logger log = LoggerFactory.getLogger(InboundProcessor.class);

    private final MessageCodec codec;
    private final Inbox inbox;
    private final TransactionTemplate tx;
    private final Counter duplicates;
    private final Set<String> crashBeforeAck;

    public InboundProcessor(MessageCodec codec, Inbox inbox, TransactionTemplate tx, MeterRegistry meters,
                            MessagingProperties props) {
        this.codec = codec;
        this.inbox = inbox;
        this.tx = tx;
        this.crashBeforeAck = props.test().crashBeforeAckTypes();
        this.duplicates = Counter.builder("inbox.duplicates")
                .description("Redelivered messages skipped by the inbox").register(meters);
    }

    public void process(String json, Acknowledgment ack, Consumer<Envelope> handler) {
        Envelope envelope = codec.decode(json);
        try (var a = MDC.putCloseable("orderId", envelope.orderId().toString());
             var b = MDC.putCloseable("sagaId", envelope.sagaId().toString());
             var c = MDC.putCloseable("messageId", envelope.messageId().toString())) {
            Boolean handled = tx.execute(s -> {
                if (!inbox.firstDelivery(envelope.messageId())) {
                    return false;
                }
                handler.accept(envelope);
                return true;
            });
            if (Boolean.TRUE.equals(handled)) {
                log.info("Handled {} {}", envelope.type(), envelope.messageId());
                if (crashBeforeAck.contains(envelope.type())) {
                    // Failure-matrix row 7: die like kill -9 after the commit, before the offset
                    // commit. Only first deliveries halt, so the redelivery after restart passes.
                    log.error("TEST HOOK crash-before-ack: halting after committing {} {}", envelope.type(),
                            envelope.messageId());
                    Runtime.getRuntime().halt(137);
                }
            } else {
                duplicates.increment();
                log.info("Skipped duplicate {} {}", envelope.type(), envelope.messageId());
            }
        }
        if (ack != null) {
            ack.acknowledge();
        }
    }
}
