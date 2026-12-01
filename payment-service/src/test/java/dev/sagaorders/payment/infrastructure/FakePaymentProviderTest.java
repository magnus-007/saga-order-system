package dev.sagaorders.payment.infrastructure;

import dev.sagaorders.payment.application.PaymentProvider;
import dev.sagaorders.payment.infrastructure.provider.FakePaymentProvider;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class FakePaymentProviderTest {

    private final FakePaymentProvider provider = new FakePaymentProvider(Duration.ofMillis(300));

    @Test
    void tokensBehaveAsSpecified() {
        assertThat(provider.charge(UUID.randomUUID(), 100, "INR", "tok_ok")).isInstanceOf(PaymentProvider.Approved.class);
        assertThat(provider.charge(UUID.randomUUID(), 100, "INR", "tok_decline")).isInstanceOf(PaymentProvider.Declined.class);
        assertThat(provider.charge(UUID.randomUUID(), 100, "INR", "tok_unknown")).isInstanceOf(PaymentProvider.Declined.class);
    }

    @Test
    void slowTokenSucceedsAfterTheDelay() {
        long start = System.nanoTime();
        assertThat(provider.charge(UUID.randomUUID(), 100, "INR", "tok_slow")).isInstanceOf(PaymentProvider.Approved.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(300));
    }

    @Test
    void chargesAndRefundsAreIdempotentPerOrder() {
        UUID order = UUID.randomUUID();
        assertThat(provider.charge(order, 100, "INR", "tok_ok")).isEqualTo(provider.charge(order, 100, "INR", "tok_ok"));
        assertThat(provider.refund(order, "x", 100, "INR")).isEqualTo(provider.refund(order, "x", 100, "INR"));
    }
}
