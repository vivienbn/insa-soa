package com.ecommerce.order.model;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Commande. customerId est une référence logique vers customer-service :
 * aucune clé étrangère, car les clients sont dans une autre base.
 */
@Entity
@Table(name = "orders")
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 36)
    private String orderNumber;

    @Column(nullable = false)
    private Long customerId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR) // VARCHAR et non ENUM natif MySQL (schéma géré par Flyway)
    @Column(nullable = false, length = 20)
    private OrderStatus status;

    /**
     * Incrémentée à chaque modification des lignes. Transmise à inventory-service et renvoyée
     * dans ses réponses : une réponse portant une ancienne révision est ignorée.
     */
    @Column(nullable = false)
    private Integer revision;

    @Column(nullable = false, precision = 14, scale = 2)
    private BigDecimal totalAmount = BigDecimal.ZERO;

    @Column(length = 500)
    private String statusReason;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("id")
    private List<OrderLineItem> items = new ArrayList<>();

    /**
     * Verrouillage optimiste : une requête REST et un événement d'inventory-service peuvent
     * modifier la même commande en même temps ; le perdant échoue (409 ou nouvel essai du message).
     */
    @Version
    private Long version;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    protected Order() {
    }

    public Order(Long customerId) {
        this.customerId = customerId;
        this.orderNumber = UUID.randomUUID().toString();
        this.status = OrderStatus.CREATED;
        this.revision = 1;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = LocalDateTime.now();
        this.updatedAt = this.createdAt;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }

    /** Remplace les lignes ; les prix seront fixés par la réponse d'inventory-service. */
    public void replaceItems(Map<String, Integer> quantitiesBySku) {
        items.forEach(i -> i.setOrder(null));
        items.clear();
        quantitiesBySku.forEach((sku, qty) -> {
            OrderLineItem item = new OrderLineItem(sku, qty);
            item.setOrder(this);
            items.add(item);
        });
        this.totalAmount = BigDecimal.ZERO;
    }

    /** Nouvelle version de la commande à faire valider par inventory-service. */
    public void startNewRevision() {
        this.revision++;
        this.status = OrderStatus.CREATED;
        this.statusReason = null;
    }

    /** Applique les prix unitaires fournis par inventory-service (source de vérité) et recalcule le total. */
    public void applyPrices(Map<String, BigDecimal> unitPriceBySku) {
        items.forEach(i -> {
            BigDecimal price = unitPriceBySku.get(i.getSku());
            if (price != null) {
                i.setUnitPrice(price);
            }
        });
        this.totalAmount = items.stream()
                .map(OrderLineItem::getSubTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Une commande peut être modifiée/annulée tant qu'elle n'est ni expédiée, ni annulée, ni refusée. */
    public boolean isModifiable() {
        return status == OrderStatus.CREATED
                || status == OrderStatus.PENDING_STOCK
                || status == OrderStatus.CONFIRMED;
    }

    public Long getId() { return id; }
    public String getOrderNumber() { return orderNumber; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public OrderStatus getStatus() { return status; }
    public void setStatus(OrderStatus status) { this.status = status; }
    public Integer getRevision() { return revision; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public String getStatusReason() { return statusReason; }
    public void setStatusReason(String statusReason) { this.statusReason = statusReason; }
    public List<OrderLineItem> getItems() { return items; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
}
