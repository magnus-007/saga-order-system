package dev.sagaorders.payment.domain;

import java.util.UUID;

/** A refund whose amount differs from the charge: a bug upstream, never silently "fixed". */
public class AmountMismatchException extends RuntimeException {

    public AmountMismatchException(UUID orderId, long charged, String chargedCurrency, long requested,
                                   String requestedCurrency) {
        super("Refund for order " + orderId + " asks for " + requested + " " + requestedCurrency
                + " but the charge was " + charged + " " + chargedCurrency);
    }
}
