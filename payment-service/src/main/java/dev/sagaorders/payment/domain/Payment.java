package dev.sagaorders.payment.domain;

import java.util.UUID;

/**
 * The payment record for one order. A VOIDED row is a tombstone: the saga gave up before any
 * charge was recorded, and it blocks a late ChargePayment (spec section 5).
 */
public record Payment(UUID id, UUID orderId, long amountMinor, String currency, PaymentStatus status,
                      String providerRef, long version) {

    public Payment {
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("amountMinor must be positive");
        }
        if (currency == null || !currency.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("currency must be an ISO 4217 code");
        }
    }

    Payment refunded() {
        return new Payment(id, orderId, amountMinor, currency, PaymentStatus.REFUNDED, providerRef, version);
    }
}
