package dev.sagaorders.payment.domain;

import dev.sagaorders.payment.domain.PaymentRules.RefundOutcome;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentRulesTest {

    private static final UUID ORDER = UUID.randomUUID();

    private static Payment payment(PaymentStatus status) {
        return new Payment(UUID.randomUUID(), ORDER, 1000, "INR", status, status == PaymentStatus.CHARGED ? "ref" : null, 0);
    }

    @Test
    void firstChargeCallsTheProvider() {
        assertThat(PaymentRules.charge(Optional.empty())).isInstanceOf(PaymentRules.CallProvider.class);
    }

    @Test
    void repeatedChargeReportsTheEarlierOutcome() {
        for (PaymentStatus s : new PaymentStatus[]{PaymentStatus.CHARGED, PaymentStatus.DECLINED, PaymentStatus.REFUNDED}) {
            Payment p = payment(s);
            assertThat(PaymentRules.charge(Optional.of(p))).isEqualTo(new PaymentRules.AlreadyProcessed(p));
        }
    }

    @Test
    void voidTombstoneBlocksALateCharge() {
        Payment tombstone = payment(PaymentStatus.VOIDED);
        assertThat(PaymentRules.charge(Optional.of(tombstone))).isEqualTo(new PaymentRules.BlockedByVoid(tombstone));
    }

    @Test
    void refundOfAChargeCallsTheProviderAndEndsRefunded() {
        Payment charged = payment(PaymentStatus.CHARGED);
        var decision = (PaymentRules.CallProviderRefund) PaymentRules.refund(UUID.randomUUID(), ORDER, 1000, "INR",
                Optional.of(charged));
        assertThat(decision.afterRefund().status()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(decision.afterRefund().providerRef()).isEqualTo("ref");
    }

    @Test
    void refundWithNoPaymentWritesAVoidTombstoneCarryingTheOrderAmount() {
        UUID id = UUID.randomUUID();
        var decision = (PaymentRules.WriteVoidTombstone) PaymentRules.refund(id, ORDER, 1000, "INR", Optional.empty());
        assertThat(decision.tombstone()).isEqualTo(new Payment(id, ORDER, 1000, "INR", PaymentStatus.VOIDED, null, 0));
    }

    @Test
    void repeatedOrPointlessRefundsDoNothing() {
        var refunded = (PaymentRules.NothingToRefund) PaymentRules.refund(UUID.randomUUID(), ORDER, 1000, "INR",
                Optional.of(payment(PaymentStatus.REFUNDED)));
        assertThat(refunded.outcome()).isEqualTo(RefundOutcome.REFUNDED);
        var voided = (PaymentRules.NothingToRefund) PaymentRules.refund(UUID.randomUUID(), ORDER, 1000, "INR",
                Optional.of(payment(PaymentStatus.VOIDED)));
        assertThat(voided.outcome()).isEqualTo(RefundOutcome.VOIDED);
        var declined = (PaymentRules.NothingToRefund) PaymentRules.refund(UUID.randomUUID(), ORDER, 1000, "INR",
                Optional.of(payment(PaymentStatus.DECLINED)));
        assertThat(declined.outcome()).isEqualTo(RefundOutcome.VOIDED);
    }

    @Test
    void refundAmountMustMatchTheCharge() {
        assertThatThrownBy(() -> PaymentRules.refund(UUID.randomUUID(), ORDER, 999, "INR",
                Optional.of(payment(PaymentStatus.CHARGED)))).isInstanceOf(AmountMismatchException.class);
        assertThatThrownBy(() -> PaymentRules.refund(UUID.randomUUID(), ORDER, 1000, "USD",
                Optional.of(payment(PaymentStatus.CHARGED)))).isInstanceOf(AmountMismatchException.class);
    }
}
