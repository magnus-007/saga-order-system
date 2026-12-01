package dev.sagaorders.payment.infrastructure.messaging;

import dev.sagaorders.payment.application.PaymentCommandHandler;
import dev.sagaorders.messaging.InboundProcessor;
import dev.sagaorders.messaging.Topics;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Component
class PaymentCommandListener {

    private final InboundProcessor processor;
    private final PaymentCommandHandler handler;

    PaymentCommandListener(InboundProcessor processor, PaymentCommandHandler handler) {
        this.processor = processor;
        this.handler = handler;
    }

    @KafkaListener(id = "payment-commands", idIsGroup = false, topics = Topics.PAYMENT_COMMANDS)
    void on(String message, Acknowledgment ack) {
        processor.process(message, ack, handler::handle);
    }
}
