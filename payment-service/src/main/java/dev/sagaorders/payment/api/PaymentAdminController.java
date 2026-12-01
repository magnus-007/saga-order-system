package dev.sagaorders.payment.api;

import dev.sagaorders.payment.application.PaymentService;
import dev.sagaorders.payment.domain.Payment;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/admin/v1/payments")
class PaymentAdminController {

    private final PaymentService payments;

    PaymentAdminController(PaymentService payments) {
        this.payments = payments;
    }

    public record PaymentResponse(UUID paymentId, UUID orderId, long amountMinor, String currency, String status,
                                  String providerRef) {
        static PaymentResponse from(Payment p) {
            return new PaymentResponse(p.id(), p.orderId(), p.amountMinor(), p.currency(), p.status().name(),
                    p.providerRef());
        }
    }

    @GetMapping("/{orderId}")
    ResponseEntity<PaymentResponse> get(@PathVariable("orderId") String orderId) {
        UUID id;
        try {
            id = UUID.fromString(orderId);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
        return payments.find(id).map(p -> ResponseEntity.ok(PaymentResponse.from(p)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
