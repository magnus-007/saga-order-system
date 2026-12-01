package dev.sagaorders.messaging;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MessageCodecTest {

    private final MessageCodec codec = new MessageCodec(JsonMapper.builder().build());
    private final UUID saga = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();

    private Envelope reserve() {
        return Envelope.create(MessageTypes.RESERVE_STOCK, saga, order, null,
                codec.payload(Map.of("lines", List.of(Map.of("sku", "BOOK-001", "quantity", 2)))));
    }

    @Test
    void roundTripsAnEnvelope() {
        Envelope original = reserve();
        Envelope decoded = codec.decode(codec.encode(original));

        assertThat(decoded).usingRecursiveComparison().ignoringFields("payload").isEqualTo(original);
        assertThat(decoded.payload().path("lines").get(0).path("sku").asString()).isEqualTo("BOOK-001");
        assertThat(decoded.correlationId()).isEqualTo(saga);
        assertThat(decoded.topic()).isEqualTo(Topics.INVENTORY_COMMANDS);
    }

    @Test
    void repliesCarryTheSagaAndPointAtTheirCause() {
        Envelope request = reserve();
        Envelope reply = Envelope.replyTo(request, MessageTypes.STOCK_RESERVED,
                codec.payload(Map.of("reservationId", UUID.randomUUID().toString())));

        assertThat(reply.causationId()).isEqualTo(request.messageId());
        assertThat(reply.sagaId()).isEqualTo(saga);
        assertThat(reply.topic()).isEqualTo(Topics.SAGA_REPLIES);
        assertThat(reply.messageId()).isNotEqualTo(request.messageId());
    }

    @Test
    void everyMessageTypeHasASchemaThatAcceptsAValidExample() {
        Map<String, Object> examples = Map.ofEntries(
                Map.entry("ReserveStock", Map.of("lines", List.of(Map.of("sku", "A", "quantity", 1)))),
                Map.entry("StockReserved", Map.of("reservationId", UUID.randomUUID().toString())),
                Map.entry("StockReservationFailed", Map.of("reason", "OUT_OF_STOCK", "sku", "A")),
                Map.entry("ReleaseStock", Map.of("reason", "PAYMENT_DECLINED")),
                Map.entry("StockReleased", Map.of()),
                Map.entry("CommitStock", Map.of()),
                Map.entry("StockCommitted", Map.of()),
                Map.entry("ChargePayment", Map.of("amountMinor", 100, "currency", "INR", "paymentToken", "tok_ok")),
                Map.entry("PaymentCharged", Map.of("paymentId", UUID.randomUUID().toString(), "providerRef", "ref")),
                Map.entry("PaymentDeclined", Map.of("reason", "CARD_DECLINED")),
                Map.entry("RefundPayment", Map.of("amountMinor", 100, "currency", "INR", "reason", "TIMEOUT")),
                Map.entry("PaymentRefunded", Map.of("outcome", "VOIDED")),
                Map.entry("OrderConfirmed", Map.of()),
                Map.entry("OrderCancelled", Map.of("reason", "OUT_OF_STOCK")));
        assertThat(examples.keySet()).containsExactlyInAnyOrderElementsOf(MessageTypes.all());
        examples.forEach((type, payload) -> {
            Envelope e = Envelope.create(type, saga, order, UUID.randomUUID(), codec.payload(payload));
            assertThat(codec.decode(codec.encode(e)).type()).isEqualTo(type);
        });
    }

    @Test
    void refundPaymentMustCarryTheAmount() {
        Envelope e = Envelope.create(MessageTypes.REFUND_PAYMENT, saga, order, null, codec.payload(Map.of("reason", "x")));
        assertThatThrownBy(() -> codec.encode(e)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unreadableUnknownAndInvalidMessagesArePoison() {
        assertThatThrownBy(() -> codec.decode("{nope")).isInstanceOf(PoisonMessageException.class);
        assertThatThrownBy(() -> codec.decode("{\"type\":\"Launch\"}")).isInstanceOf(PoisonMessageException.class);
        String valid = codec.encode(reserve());
        assertThatThrownBy(() -> codec.decode(valid.replace("\"quantity\":2", "\"quantity\":0")))
                .isInstanceOf(PoisonMessageException.class).hasMessageContaining("ReserveStock");
        assertThatThrownBy(() -> codec.decode(valid.replace(order.toString(), "not-a-uuid")))
                .isInstanceOf(PoisonMessageException.class);
    }

    @Test
    void unknownFieldsAreIgnored() {
        String withExtra = codec.encode(reserve()).replace("\"payload\":{", "\"payload\":{\"futureField\":1,");
        assertThat(codec.decode(withExtra).type()).isEqualTo(MessageTypes.RESERVE_STOCK);
    }

    @Test
    void toStringNeverPrintsThePayload() {
        Envelope charge = Envelope.create(MessageTypes.CHARGE_PAYMENT, saga, order, null,
                codec.payload(Map.of("amountMinor", 1, "currency", "INR", "paymentToken", "tok_secret")));
        assertThat(charge.toString()).doesNotContain("tok_secret");
    }
}
