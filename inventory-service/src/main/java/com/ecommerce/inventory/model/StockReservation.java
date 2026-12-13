package com.ecommerce.inventory.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

/**
 * Ligne de réservation de stock d'une commande. inventory-service garde ainsi sa propre
 * trace de ce qu'il a réservé pour chaque commande : pour libérer le stock, order-service
 * n'a qu'à envoyer l'identifiant de la commande.
 * Les lignes au statut PENDING constituent les commandes en attente d'approvisionnement.
 * orderId est une référence logique : pas de clé étrangère vers la base de order-service.
 */
@Entity
@Table(name = "stock_reservations")
public class StockReservation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long orderId;

    /** Révision de la commande à laquelle répond cette réservation (renvoyée à order-service). */
    @Column(nullable = false)
    private Integer orderRevision;

    @Column(nullable = false, length = 64)
    private String sku;

    @Column(nullable = false)
    private Integer quantity;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR) // VARCHAR et non ENUM natif MySQL (schéma géré par Flyway)
    @Column(nullable = false, length = 20)
    private ReservationStatus status;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    protected StockReservation() {
    }

    public StockReservation(Long orderId, Integer orderRevision, String sku, Integer quantity,
                            ReservationStatus status) {
        this.orderId = orderId;
        this.orderRevision = orderRevision;
        this.sku = sku;
        this.quantity = quantity;
        this.status = status;
        this.createdAt = LocalDateTime.now();
    }

    public void changeStatus(ReservationStatus newStatus) {
        this.status = newStatus;
        this.updatedAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public Long getOrderId() { return orderId; }
    public Integer getOrderRevision() { return orderRevision; }
    public String getSku() { return sku; }
    public Integer getQuantity() { return quantity; }
    public ReservationStatus getStatus() { return status; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
}
