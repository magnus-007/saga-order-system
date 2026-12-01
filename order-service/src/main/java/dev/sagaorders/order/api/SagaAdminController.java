package dev.sagaorders.order.api;

import dev.sagaorders.order.application.SagaQueryService;
import dev.sagaorders.order.application.SagaRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** GET /admin/v1/sagas/{orderId}: saga state plus its full step log (spec section 6), role admin. */
@RestController
@RequestMapping("/admin/v1/sagas")
class SagaAdminController {

    private final SagaQueryService sagas;

    SagaAdminController(SagaQueryService sagas) {
        this.sagas = sagas;
    }

    public record StepResponse(String fromState, String toState, UUID triggerMessageId, String note, Instant at) {
    }

    public record SagaResponse(UUID sagaId, UUID orderId, String state, Instant deadlineAt, int attempt,
                               Instant createdAt, Instant updatedAt, List<StepResponse> steps) {
        static SagaResponse from(SagaRepository.SagaDetails d) {
            return new SagaResponse(d.sagaId(), d.orderId(), d.state().name(), d.deadlineAt(), d.attempt(),
                    d.createdAt(), d.updatedAt(), d.steps().stream().map(s -> new StepResponse(
                    s.fromState() == null ? null : s.fromState().name(), s.toState().name(), s.triggerMessageId(),
                    s.note(), s.at())).toList());
        }
    }

    @GetMapping("/{orderId}")
    ResponseEntity<SagaResponse> get(@PathVariable("orderId") String orderId) {
        UUID id;
        try {
            id = UUID.fromString(orderId);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
        return sagas.find(id).map(d -> ResponseEntity.ok(SagaResponse.from(d)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
