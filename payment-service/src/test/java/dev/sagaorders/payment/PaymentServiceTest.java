package dev.sagaorders.payment;

import dev.sagaorders.payment.api.ApiTestBase;
import dev.sagaorders.payment.application.PaymentService;
import dev.sagaorders.payment.domain.AmountMismatchException;
import dev.sagaorders.payment.domain.PaymentRules.RefundOutcome;
import dev.sagaorders.payment.domain.PaymentStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Charge/refund/void against real Postgres and the fake provider. */
class PaymentServiceTest extends ApiTestBase {

    @Autowired
    PaymentService payments;

    @Test
    void chargeThenRefund() {
        UUID order = UUID.randomUUID();
        var charged = (PaymentService.Recorded) payments.charge(order, 5000, "INR", "tok_ok");
        assertThat(charged.payment().status()).isEqualTo(PaymentStatus.CHARGED);
        assertThat(charged.payment().providerRef()).startsWith("fake_ch_");

        var refund = payments.refund(order, 5000, "INR");
        assertThat(refund.outcome()).isEqualTo(RefundOutcome.REFUNDED);
        assertThat(payments.find(order).orElseThrow().status()).isEqualTo(PaymentStatus.REFUNDED);
    }

    @Test
    void declineIsRecorded() {
        UUID order = UUID.randomUUID();
        var result = (PaymentService.Recorded) payments.charge(order, 5000, "INR", "tok_decline");
        assertThat(result.payment().status()).isEqualTo(PaymentStatus.DECLINED);
        assertThat(payments.refund(order, 5000, "INR").outcome()).isEqualTo(RefundOutcome.VOIDED);
        assertThat(payments.find(order).orElseThrow().status()).isEqualTo(PaymentStatus.DECLINED);
    }

    @Test
    void repeatedChargeDoesNotChargeAgain() {
        UUID order = UUID.randomUUID();
        var first = (PaymentService.Recorded) payments.charge(order, 5000, "INR", "tok_ok");
        var second = (PaymentService.Recorded) payments.charge(order, 5000, "INR", "tok_ok");
        assertThat(second.payment()).isEqualTo(first.payment());
    }

    @Test
    void refundBeforeChargeVoidsAndBlocksTheLateCharge() {
        UUID order = UUID.randomUUID();
        var refund = payments.refund(order, 5000, "INR");
        assertThat(refund.outcome()).isEqualTo(RefundOutcome.VOIDED);
        assertThat(refund.payment().amountMinor()).isEqualTo(5000);

        assertThat(payments.charge(order, 5000, "INR", "tok_ok")).isInstanceOf(PaymentService.Refused.class);
        assertThat(payments.find(order).orElseThrow().status()).isEqualTo(PaymentStatus.VOIDED);
    }

    @Test
    void repeatedRefundIsHarmless() {
        UUID order = UUID.randomUUID();
        payments.charge(order, 5000, "INR", "tok_ok");
        payments.refund(order, 5000, "INR");
        assertThat(payments.refund(order, 5000, "INR").outcome()).isEqualTo(RefundOutcome.REFUNDED);
    }

    @Test
    void refundForTheWrongAmountIsRejected() {
        UUID order = UUID.randomUUID();
        payments.charge(order, 5000, "INR", "tok_ok");
        assertThatThrownBy(() -> payments.refund(order, 4999, "INR")).isInstanceOf(AmountMismatchException.class);
        assertThat(payments.find(order).orElseThrow().status()).isEqualTo(PaymentStatus.CHARGED);
    }

    @Test
    void slowTokenStillCharges() {
        UUID order = UUID.randomUUID();
        var result = (PaymentService.Recorded) payments.charge(order, 5000, "INR", "tok_slow");
        assertThat(result.payment().status()).isEqualTo(PaymentStatus.CHARGED);
    }
}
