package dev.sagaorders.order.api;

import java.util.Map;

/** A 400 raised by the API layer itself (header and query-parameter checks). */
class InvalidRequestException extends RuntimeException {

    private final transient Map<String, String> errors;

    InvalidRequestException(Map<String, String> errors) {
        super("Invalid request");
        this.errors = Map.copyOf(errors);
    }

    Map<String, String> errors() {
        return errors;
    }
}
