package dev.sagaorders.order.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "saga_instances")
public class SagaInstanceEntity {

    @Id
    private UUID id;

    @Column(name = "order_id", nullable = false, unique = true)
    private UUID orderId;

    @Column(nullable = false)
    private String state;

    @Column(name = "deadline_at")
    private Instant deadlineAt;

    @Column(nullable = false)
    private int attempt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected SagaInstanceEntity() {
    }

    public SagaInstanceEntity(UUID id, UUID orderId, String state, Instant now) {
        this.id = id;
        this.orderId = orderId;
        this.state = state;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Entering a new state resets the per-step retry counter and deadline (set from M3). */
    public void moveTo(String newState, Instant now) {
        this.state = newState;
        this.attempt = 0;
        this.deadlineAt = null;
        this.updatedAt = now;
    }

    public UUID getId() { return id; }
    public UUID getOrderId() { return orderId; }
    public String getState() { return state; }
    public Instant getDeadlineAt() { return deadlineAt; }
    public int getAttempt() { return attempt; }
}
