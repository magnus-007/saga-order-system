package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.CatalogItem;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;

/** Port: the price catalog. */
public interface CatalogRepository {

    Map<String, CatalogItem> findBySkus(Collection<String> skus);

    Optional<CatalogItem> find(String sku);

    CatalogItem save(CatalogItem item);
}
