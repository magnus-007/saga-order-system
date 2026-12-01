package dev.sagaorders.order.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "catalog")
public class CatalogEntity {

    @Id
    private String sku;

    @Column(name = "unit_price_minor", nullable = false)
    private long unitPriceMinor;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 3)
    private String currency;

    @Column(nullable = false)
    private boolean active;

    protected CatalogEntity() {
    }

    public CatalogEntity(String sku, long unitPriceMinor, String currency, boolean active) {
        this.sku = sku;
        update(unitPriceMinor, currency, active);
    }

    public void update(long unitPriceMinor, String currency, boolean active) {
        this.unitPriceMinor = unitPriceMinor;
        this.currency = currency;
        this.active = active;
    }

    public String getSku() { return sku; }
    public long getUnitPriceMinor() { return unitPriceMinor; }
    public String getCurrency() { return currency; }
    public boolean isActive() { return active; }
}
