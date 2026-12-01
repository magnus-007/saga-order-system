package dev.sagaorders.inventory.application;

import dev.sagaorders.inventory.domain.ReservationLine;
import dev.sagaorders.inventory.domain.ReservationRules;
import dev.sagaorders.messaging.Envelope;
import dev.sagaorders.messaging.MessageCodec;
import dev.sagaorders.messaging.MessageTypes;
import dev.sagaorders.messaging.OutboxWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * Handles inventory.commands (spec section 7). Runs inside the inbox transaction, so the stock
 * change and the reply written to the outbox commit together.
 */
@Service
public class InventoryCommandHandler {

    private static final Logger log = LoggerFactory.getLogger(InventoryCommandHandler.class);

    record ReserveStockPayload(List<Line> lines) {
        record Line(String sku, int quantity) {
        }
    }

    private final ReservationService reservations;
    private final OutboxWriter outbox;
    private final MessageCodec codec;

    public InventoryCommandHandler(ReservationService reservations, OutboxWriter outbox, MessageCodec codec) {
        this.reservations = reservations;
        this.outbox = outbox;
        this.codec = codec;
    }

    public void handle(Envelope command) {
        switch (command.type()) {
            case MessageTypes.RESERVE_STOCK -> reserve(command);
            case MessageTypes.RELEASE_STOCK -> release(command);
            case MessageTypes.COMMIT_STOCK -> commit(command);
            default -> log.warn("Ignoring {} on inventory.commands", command.type());
        }
    }

    private void reserve(Envelope command) {
        var lines = codec.payload(command, ReserveStockPayload.class).lines().stream()
                .map(l -> new ReservationLine(l.sku(), l.quantity())).toList();
        switch (reservations.reserve(command.orderId(), lines)) {
            case ReservationRules.Reserved r -> reply(command, MessageTypes.STOCK_RESERVED,
                    Map.of("reservationId", r.reservation().id().toString()));
            case ReservationRules.AlreadyReserved r -> reply(command, MessageTypes.STOCK_RESERVED,
                    Map.of("reservationId", r.reservation().id().toString()));
            case ReservationRules.Failed f -> reply(command, MessageTypes.STOCK_RESERVATION_FAILED,
                    Map.of("reason", f.reason().name(), "sku", f.sku()));
            // The saga already gave up and released; it ignores any answer, so send none.
            case ReservationRules.BlockedByRelease b ->
                    log.warn("ReserveStock for order {} refused by its release tombstone", command.orderId());
        }
    }

    private void release(Envelope command) {
        switch (reservations.release(command.orderId())) {
            case ReservationRules.ReleaseAfterCommit r -> { } // logged by ReservationService; no reply
            default -> reply(command, MessageTypes.STOCK_RELEASED, Map.of());
        }
    }

    private void commit(Envelope command) {
        switch (reservations.commit(command.orderId())) {
            case ReservationRules.NothingToCommit n -> { } // logged by ReservationService; no reply
            default -> reply(command, MessageTypes.STOCK_COMMITTED, Map.of());
        }
    }

    private void reply(Envelope command, String type, Map<String, ?> payload) {
        outbox.write(Envelope.replyTo(command, type, codec.payload(payload)));
    }
}
