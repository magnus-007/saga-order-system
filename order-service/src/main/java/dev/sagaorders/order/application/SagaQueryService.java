package dev.sagaorders.order.application;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class SagaQueryService {

    private final SagaRepository sagas;

    public SagaQueryService(SagaRepository sagas) {
        this.sagas = sagas;
    }

    public Optional<SagaRepository.SagaDetails> find(UUID orderId) {
        return sagas.details(orderId);
    }
}
