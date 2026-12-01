package dev.sagaorders.order.application;

/** Same Idempotency-Key, different body: answered with 422 (spec section 6). */
public class IdempotencyKeyReusedException extends RuntimeException {

    public IdempotencyKeyReusedException() {
        super("Idempotency-Key was already used with a different request body");
    }
}
