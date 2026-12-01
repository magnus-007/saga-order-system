package dev.sagaorders.payment.infrastructure.provider;

import dev.sagaorders.payment.application.PaymentProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Simulated provider (spec section 7): tok_ok charges, tok_decline declines, tok_slow charges
 * after a configurable delay. Any other token is declined. Tokens are never logged.
 *
 * Idempotent per order like a real provider, but in memory only: a restart forgets earlier
 * charges. Good enough for a fake; the payment record in Postgres is the source of truth.
 */
@Component
public class FakePaymentProvider implements PaymentProvider {

    private final Duration slowDelay;
    private final ConcurrentMap<UUID, ChargeResult> charges = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, String> refunds = new ConcurrentHashMap<>();

    public FakePaymentProvider(@Value("${saga.payment.slow-delay}") Duration slowDelay) {
        this.slowDelay = slowDelay;
    }

    @Override
    public ChargeResult charge(UUID orderId, long amountMinor, String currency, String paymentToken) {
        ChargeResult earlier = charges.get(orderId);
        if (earlier != null) {
            return earlier;
        }
        ChargeResult result = switch (paymentToken) {
            case "tok_ok" -> new Approved(newRef("ch"));
            case "tok_slow" -> {
                sleep(slowDelay);
                yield new Approved(newRef("ch"));
            }
            case "tok_decline" -> new Declined("CARD_DECLINED");
            default -> new Declined("INVALID_TOKEN");
        };
        ChargeResult raced = charges.putIfAbsent(orderId, result);
        return raced != null ? raced : result;
    }

    @Override
    public String refund(UUID orderId, String providerRef, long amountMinor, String currency) {
        return refunds.computeIfAbsent(orderId, id -> newRef("re"));
    }

    private static String newRef(String kind) {
        return "fake_" + kind + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while simulating a slow provider", e);
        }
    }
}
