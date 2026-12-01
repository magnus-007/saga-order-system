package dev.sagaorders.order.infrastructure.messaging;

import dev.sagaorders.messaging.InboundProcessor;
import dev.sagaorders.messaging.Topics;
import dev.sagaorders.order.application.SagaOrchestrator;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Component
class SagaReplyListener {

    private final InboundProcessor processor;
    private final SagaOrchestrator orchestrator;

    SagaReplyListener(InboundProcessor processor, SagaOrchestrator orchestrator) {
        this.processor = processor;
        this.orchestrator = orchestrator;
    }

    @KafkaListener(id = "saga-replies", idIsGroup = false, topics = Topics.SAGA_REPLIES)
    void on(String message, Acknowledgment ack) {
        processor.process(message, ack, orchestrator::handle);
    }
}
