package dev.sagaorders.order.infrastructure.persistence;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "orders")
public class OrderEntity {

    @Id
    private UUID id;

    @Column(name = "customer_id", nullable = false)
    private String customerId;

    @Column(nullable = false)
    private String status;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "total_minor", nullable = false)
    private long totalMinor;

    @Column(name = "payment_token", nullable = false)
    private String paymentToken;

    @Column(name = "cancel_reason")
    private String cancelReason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "order_items", joinColumns = @JoinColumn(name = "order_id"))
    @OrderBy("sku")
    private List<Item> items = new ArrayList<>();

    protected OrderEntity() {
    }

    public OrderEntity(UUID id, String customerId, String status, String currency, long totalMinor,
                       String paymentToken, Instant now, List<Item> items) {
        this.id = id;
        this.customerId = customerId;
        this.status = status;
        this.currency = currency;
        this.totalMinor = totalMinor;
        this.paymentToken = paymentToken;
        this.createdAt = now;
        this.updatedAt = now;
        this.items = new ArrayList<>(items);
    }

    public void finish(String newStatus, String reason, Instant now) {
        this.status = newStatus;
        this.cancelReason = reason;
        this.updatedAt = now;
    }

    public UUID getId() { return id; }
    public String getCustomerId() { return customerId; }
    public String getStatus() { return status; }
    public String getCurrency() { return currency; }
    public long getTotalMinor() { return totalMinor; }
    public String getPaymentToken() { return paymentToken; }
    public String getCancelReason() { return cancelReason; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public List<Item> getItems() { return items; }

    @Embeddable
    public static class Item {
        @Column(nullable = false)
        private String sku;
        @Column(nullable = false)
        private int quantity;
        @Column(name = "unit_price_minor", nullable = false)
        private long unitPriceMinor;

        protected Item() {
        }

        public Item(String sku, int quantity, long unitPriceMinor) {
            this.sku = sku;
            this.quantity = quantity;
            this.unitPriceMinor = unitPriceMinor;
        }

        public String getSku() { return sku; }
        public int getQuantity() { return quantity; }
        public long getUnitPriceMinor() { return unitPriceMinor; }
    }
}
