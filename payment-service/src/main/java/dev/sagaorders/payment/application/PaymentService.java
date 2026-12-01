package dev.sagaorders.payment.application;

import dev.sagaorders.payment.domain.Ids;
import dev.sagaorders.payment.domain.Payment;
import dev.sagaorders.payment.domain.PaymentRules;
import dev.sagaorders.payment.domain.PaymentRules.RefundOutcome;
import dev.sagaorders.payment.domain.PaymentStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.UUID;

/**
 * Charges and refunds. Provider calls happen outside database transactions, so a slow
 * provider never holds a connection or a row lock; the provider's own idempotency (keyed by
 * order id) makes the call safe to repeat after a crash.
 *
 * In the saga, ChargePayment and RefundPayment for one order arrive on one Kafka partition and
 * are handled one at a time. The insert-if-absent checks below still guard the gaps if that
 * assumption is ever broken.
 */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    public sealed interface ChargeResult {
    }

    /**
     * Payment record now CHARGED or DECLINED (new or from before). {@code declineReason} is the
     * provider's reason for a new decline; a repeated decline reports a generic one.
     */
    public record Recorded(Payment payment, String declineReason) implements ChargeResult {
        public Recorded(Payment payment) {
            this(payment, payment.status() == PaymentStatus.DECLINED ? "DECLINED" : null);
        }
    }

    /** A VOIDED tombstone refused the charge; no money moved. */
    public record Refused(Payment tombstone) implements ChargeResult {
    }

    public record RefundResult(Payment payment, RefundOutcome outcome) {
    }

    private final PaymentRepository payments;
    private final PaymentProvider provider;
    private final TransactionTemplate tx;

    public PaymentService(PaymentRepository payments, PaymentProvider provider, TransactionTemplate tx) {
        this.payments = payments;
        this.provider = provider;
        this.tx = tx;
    }

    public ChargeResult charge(UUID orderId, long amountMinor, String currency, String paymentToken) {
        Optional<Payment> existing = payments.findByOrderId(orderId);
        switch (PaymentRules.charge(existing)) {
            case PaymentRules.AlreadyProcessed a -> {
                return new Recorded(a.payment());
            }
            case PaymentRules.BlockedByVoid b -> {
                return new Refused(b.tombstone());
            }
            case PaymentRules.CallProvider c -> {
                // fall through to the provider call below
            }
        }
        boolean approved;
        String ref;
        String declineReason = null;
        switch (provider.charge(orderId, amountMinor, currency, paymentToken)) {
            case PaymentProvider.Approved a -> {
                approved = true;
                ref = a.providerRef();
            }
            case PaymentProvider.Declined d -> {
                approved = false;
                ref = null;
                declineReason = d.reason();
            }
        }
        Payment recorded = PaymentRules.recordCharge(Ids.newId(), orderId, amountMinor, currency, approved, ref);
        if (Boolean.TRUE.equals(tx.execute(s -> payments.insertIfAbsent(recorded)))) {
            return new Recorded(recorded, declineReason);
        }
        // Someone recorded first. If it was a void, the money we just took must go back.
        Payment winner = payments.findByOrderId(orderId).orElseThrow();
        if (winner.status() == PaymentStatus.VOIDED && approved) {
            log.warn("Charge for order {} landed after it was voided; refunding at the provider", orderId);
            provider.refund(orderId, ref, amountMinor, currency);
            return new Refused(winner);
        }
        return winner.status() == PaymentStatus.VOIDED ? new Refused(winner) : new Recorded(winner);
    }

    public RefundResult refund(UUID orderId, long amountMinor, String currency) {
        for (int attempt = 0; attempt < 3; attempt++) {
            Optional<Payment> existing = payments.findByOrderId(orderId);
            switch (PaymentRules.refund(Ids.newId(), orderId, amountMinor, currency, existing)) {
                case PaymentRules.NothingToRefund n -> {
                    return new RefundResult(n.payment(), n.outcome());
                }
                case PaymentRules.WriteVoidTombstone w -> {
                    if (Boolean.TRUE.equals(tx.execute(s -> payments.insertIfAbsent(w.tombstone())))) {
                        return new RefundResult(w.tombstone(), RefundOutcome.VOIDED);
                    }
                }
                case PaymentRules.CallProviderRefund r -> {
                    provider.refund(orderId, r.payment().providerRef(), amountMinor, currency);
                    Payment refunded = r.afterRefund();
                    if (Boolean.TRUE.equals(tx.execute(s -> payments.update(refunded)))) {
                        return new RefundResult(refunded, RefundOutcome.REFUNDED);
                    }
                }
            }
            // Lost a race with a concurrent writer: re-read and decide again.
        }
        throw new IllegalStateException("Refund for order " + orderId + " kept conflicting; will be retried");
    }

    public Optional<Payment> find(UUID orderId) {
        return payments.findByOrderId(orderId);
    }
}
