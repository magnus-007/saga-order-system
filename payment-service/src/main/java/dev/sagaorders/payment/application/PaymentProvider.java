package dev.sagaorders.payment.application;

import java.util.UUID;

/**
 * Port: the payment provider. Calls carry the order id as an idempotency key, so a retry after
 * a crash returns the original result instead of charging twice (as real providers do).
 */
public interface PaymentProvider {

    sealed interface ChargeResult {
    }

    record Approved(String providerRef) implements ChargeResult {
    }

    record Declined(String reason) implements ChargeResult {
    }

    ChargeResult charge(UUID orderId, long amountMinor, String currency, String paymentToken);

    /** Refunds a charge in full; returns the provider's refund reference. */
    String refund(UUID orderId, String providerRef, long amountMinor, String currency);
}
