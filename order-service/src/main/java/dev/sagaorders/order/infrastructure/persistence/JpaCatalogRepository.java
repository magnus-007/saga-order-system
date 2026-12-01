package dev.sagaorders.order.infrastructure.persistence;

import dev.sagaorders.order.application.CatalogRepository;
import dev.sagaorders.order.domain.CatalogItem;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Repository
class JpaCatalogRepository implements CatalogRepository {

    private final EntityManager em;

    JpaCatalogRepository(EntityManager em) {
        this.em = em;
    }

    @Override
    public Map<String, CatalogItem> findBySkus(Collection<String> skus) {
        if (skus.isEmpty()) {
            return Map.of();
        }
        return em.createQuery("SELECT c FROM CatalogEntity c WHERE c.sku IN :skus", CatalogEntity.class)
                .setParameter("skus", skus)
                .getResultStream()
                .map(JpaCatalogRepository::toDomain)
                .collect(Collectors.toMap(CatalogItem::sku, c -> c));
    }

    @Override
    public Optional<CatalogItem> find(String sku) {
        return Optional.ofNullable(em.find(CatalogEntity.class, sku)).map(JpaCatalogRepository::toDomain);
    }

    @Override
    public CatalogItem save(CatalogItem item) {
        CatalogEntity existing = em.find(CatalogEntity.class, item.sku());
        if (existing == null) {
            em.persist(new CatalogEntity(item.sku(), item.unitPriceMinor(), item.currency(), item.active()));
        } else {
            existing.update(item.unitPriceMinor(), item.currency(), item.active());
        }
        return item;
    }

    private static CatalogItem toDomain(CatalogEntity e) {
        return new CatalogItem(e.getSku(), e.getUnitPriceMinor(), e.getCurrency(), e.isActive());
    }
}
