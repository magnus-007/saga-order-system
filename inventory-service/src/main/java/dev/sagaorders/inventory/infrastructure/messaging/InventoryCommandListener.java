package dev.sagaorders.inventory.infrastructure.messaging;

import dev.sagaorders.inventory.application.InventoryCommandHandler;
import dev.sagaorders.messaging.InboundProcessor;
import dev.sagaorders.messaging.Topics;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Component
class InventoryCommandListener {

    private final InboundProcessor processor;
    private final InventoryCommandHandler handler;

    InventoryCommandListener(InboundProcessor processor, InventoryCommandHandler handler) {
        this.processor = processor;
        this.handler = handler;
    }

    @KafkaListener(id = "inventory-commands", idIsGroup = false, topics = Topics.INVENTORY_COMMANDS)
    void on(String message, Acknowledgment ack) {
        processor.process(message, ack, handler::handle);
    }
}
