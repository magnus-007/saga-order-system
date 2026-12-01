package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.FieldError;

import java.util.List;

public class OrderValidationException extends RuntimeException {

    private final transient List<FieldError> errors;

    public OrderValidationException(List<FieldError> errors) {
        super("Order rejected: " + errors.size() + " invalid field(s)");
        this.errors = List.copyOf(errors);
    }

    public List<FieldError> errors() {
        return errors;
    }
}
