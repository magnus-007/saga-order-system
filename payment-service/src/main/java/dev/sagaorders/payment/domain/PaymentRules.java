package dev.sagaorders.payment.domain;

import java.util.Optional;
import java.util.UUID;

/**
 * The charge and refund decisions from spec section 7, as pure functions over the order's
 * existing payment record (if any). Applying a rule twice gives the same answer without a
 * second provider call.
 */
public final class PaymentRules {

    private PaymentRules() {
    }

    // ---- Charge --------------------------------------------------------------------------

    public sealed interface ChargeDecision {
    }

    /** No record yet: call the provider, then record the result. */
    public record CallProvider() implements ChargeDecision {
    }

    /** The order was already charged, declined or refunded: report that outcome again. */
    public record AlreadyProcessed(Payment payment) implements ChargeDecision {
    }

    /** A VOIDED tombstone exists: the saga already gave up, so no money may move. */
    public record BlockedByVoid(Payment tombstone) implements ChargeDecision {
    }

    public static ChargeDecision charge(Optional<Payment> existing) {
        if (existing.isEmpty()) {
            return new CallProvider();
        }
        Payment p = existing.get();
        return p.status() == PaymentStatus.VOIDED ? new BlockedByVoid(p) : new AlreadyProcessed(p);
    }

    /** The record written after the provider answered. */
    public static Payment recordCharge(UUID paymentId, UUID orderId, long amountMinor, String currency,
                                       boolean approved, String providerRef) {
        return new Payment(paymentId, orderId, amountMinor, currency,
                approved ? PaymentStatus.CHARGED : PaymentStatus.DECLINED, providerRef, 0);
    }

    // ---- Refund (compensation) -----------------------------------------------------------

    public enum RefundOutcome { REFUNDED, VOIDED }

    public sealed interface RefundDecision {
    }

    /** Money was taken: refund it at the provider, then mark the record REFUNDED. */
    public record CallProviderRefund(Payment payment) implements RefundDecision {
        public Payment afterRefund() {
            return payment.refunded();
        }
    }

    /** Nothing was ever recorded: write a VOIDED tombstone so a late charge is refused. */
    public record WriteVoidTombstone(Payment tombstone) implements RefundDecision {
    }

    /** Already refunded, voided, or never succeeded (declined): nothing to do. */
    public record NothingToRefund(Payment payment, RefundOutcome outcome) implements RefundDecision {
    }

    /**
     * {@code amountMinor} and {@code currency} come from the order record (ADR-0005): they let a
     * tombstone satisfy the table's NOT NULL / CHECK constraints and let us verify a refund
     * matches its charge.
     */
    public static RefundDecision refund(UUID tombstoneId, UUID orderId, long amountMinor, String currency,
                                        Optional<Payment> existing) {
        if (existing.isEmpty()) {
            return new WriteVoidTombstone(
                    new Payment(tombstoneId, orderId, amountMinor, currency, PaymentStatus.VOIDED, null, 0));
        }
        Payment p = existing.get();
        if (p.amountMinor() != amountMinor || !p.currency().equals(currency)) {
            throw new AmountMismatchException(orderId, p.amountMinor(), p.currency(), amountMinor, currency);
        }
        return switch (p.status()) {
            case CHARGED -> new CallProviderRefund(p);
            case REFUNDED -> new NothingToRefund(p, RefundOutcome.REFUNDED);
            // A decline took no money, so the outcome is the same as a void.
            case VOIDED, DECLINED -> new NothingToRefund(p, RefundOutcome.VOIDED);
        };
    }
}
