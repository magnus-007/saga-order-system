package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.CatalogItem;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CatalogAdminService {

    private final CatalogRepository catalog;

    public CatalogAdminService(CatalogRepository catalog) {
        this.catalog = catalog;
    }

    @Transactional
    public CatalogItem upsert(CatalogItem item) {
        return catalog.save(item);
    }
}
