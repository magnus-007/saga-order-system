package dev.sagaorders.messaging;

/**
 * A message that can never be processed: unreadable JSON, unknown type or a schema violation.
 * Sent straight to the dead-letter topic and never retried (spec section 9).
 */
public class PoisonMessageException extends RuntimeException {

    public PoisonMessageException(String message) {
        super(message);
    }

    public PoisonMessageException(String message, Throwable cause) {
        super(message, cause);
    }
}
