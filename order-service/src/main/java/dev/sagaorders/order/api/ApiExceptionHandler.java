package dev.sagaorders.order.api;

import dev.sagaorders.order.application.IdempotencyKeyReusedException;
import dev.sagaorders.order.application.OrderValidationException;
import dev.sagaorders.order.domain.FieldError;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.LinkedHashMap;
import java.util.Map;

/** RFC 9457 problem documents for every API error; 400s list the offending fields. */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(OrderValidationException.class)
    ProblemDetail orderInvalid(OrderValidationException e) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (FieldError fe : e.errors()) {
            fields.merge(fe.field(), fe.message(), (a, b) -> a + "; " + b);
        }
        return badRequest(fields);
    }

    @ExceptionHandler(InvalidRequestException.class)
    ProblemDetail invalidRequest(InvalidRequestException e) {
        return badRequest(e.errors());
    }

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ProblemDetail keyReused(IdempotencyKeyReusedException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
        p.setTitle("Idempotency key reused");
        return p;
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex, HttpHeaders headers,
                                                                  HttpStatusCode status, WebRequest request) {
        Map<String, String> fields = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(fe -> fields.merge(fe.getField(), String.valueOf(fe.getDefaultMessage()), (a, b) -> a + "; " + b));
        ex.getBindingResult().getGlobalErrors()
                .forEach(ge -> fields.merge(ge.getObjectName(), String.valueOf(ge.getDefaultMessage()), (a, b) -> a + "; " + b));
        return ResponseEntity.badRequest().body(badRequest(fields));
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
                                                                            HttpHeaders headers, HttpStatusCode status,
                                                                            WebRequest request) {
        Map<String, String> fields = new LinkedHashMap<>();
        ex.getParameterValidationResults().forEach(r -> r.getResolvableErrors().forEach(err ->
                fields.merge(r.getMethodParameter().getParameterName(), String.valueOf(err.getDefaultMessage()),
                        (a, b) -> a + "; " + b)));
        return ResponseEntity.badRequest().body(badRequest(fields));
    }

    private static ProblemDetail badRequest(Map<String, String> fields) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "The request is invalid");
        p.setTitle("Validation failed");
        p.setProperty("errors", fields.entrySet().stream()
                .map(e -> Map.of("field", e.getKey(), "message", e.getValue()))
                .toList());
        return p;
    }

}
