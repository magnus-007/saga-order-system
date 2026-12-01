package dev.sagaorders.order.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.util.UUID;

/** Append-only audit row; the runtime DB user has INSERT but not UPDATE or DELETE. */
@Entity
@Immutable
@Table(name = "saga_step_log")
public class SagaStepLogEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "saga_id", nullable = false)
    private UUID sagaId;

    @Column(name = "from_state")
    private String fromState;

    @Column(name = "to_state", nullable = false)
    private String toState;

    @Column(name = "trigger_message_id")
    private UUID triggerMessageId;

    private String note;

    @Column(nullable = false)
    private Instant at;

    protected SagaStepLogEntity() {
    }

    public SagaStepLogEntity(UUID sagaId, String fromState, String toState, UUID triggerMessageId,
                             String note, Instant at) {
        this.sagaId = sagaId;
        this.fromState = fromState;
        this.toState = toState;
        this.triggerMessageId = triggerMessageId;
        this.note = note;
        this.at = at;
    }
}
