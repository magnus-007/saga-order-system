package dev.sagaorders.order.infrastructure.persistence;

import dev.sagaorders.order.application.SagaRecord;
import dev.sagaorders.order.application.SagaRepository;
import dev.sagaorders.order.domain.SagaState;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
class JpaSagaRepository implements SagaRepository {

    private final EntityManager em;

    JpaSagaRepository(EntityManager em) {
        this.em = em;
    }

    @Override
    public Optional<SagaRecord> findByOrderId(UUID orderId) {
        return em.createQuery("SELECT s FROM SagaInstanceEntity s WHERE s.orderId = :orderId", SagaInstanceEntity.class)
                .setParameter("orderId", orderId)
                .getResultStream()
                .findFirst()
                .map(s -> new SagaRecord(s.getId(), s.getOrderId(), SagaState.valueOf(s.getState())));
    }

    @Override
    public void moveTo(SagaRecord saga, SagaState to, UUID triggerMessageId, String note) {
        Instant now = Instant.now();
        SagaInstanceEntity entity = em.find(SagaInstanceEntity.class, saga.id());
        if (!entity.getState().equals(saga.state().name())) {
            // Someone moved it after we read it; failing makes the message retry on fresh state.
            throw new IllegalStateException("Saga " + saga.id() + " changed concurrently");
        }
        entity.moveTo(to.name(), now); // @Version makes the UPDATE fail if another writer committed first
        em.persist(new SagaStepLogEntity(saga.id(), saga.state().name(), to.name(), triggerMessageId, note, now));
    }

    @Override
    public void log(SagaRecord saga, UUID triggerMessageId, String note) {
        em.persist(new SagaStepLogEntity(saga.id(), saga.state().name(), saga.state().name(), triggerMessageId, note,
                Instant.now()));
    }
}
