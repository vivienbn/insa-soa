package com.ecommerce.order.model;

/**
 * Cycle de vie d'une commande (saga chorégraphiée avec inventory-service) :
 *
 * <pre>
 *   CREATED ──stock.reserved──► CONFIRMED ──ship──► SHIPPED
 *      │  └──stock.pending───► PENDING_STOCK ──stock.reserved (après appro.)──► CONFIRMED
 *      └─────stock.rejected──► REJECTED
 *   CREATED / PENDING_STOCK / CONFIRMED ──cancel──► CANCELLED
 * </pre>
 */
public enum OrderStatus {
    /** Commande enregistrée, réponse de inventory-service attendue */
    CREATED,
    /** Stock insuffisant : en attente d'approvisionnement (géré par inventory-service) */
    PENDING_STOCK,
    /** Stock réservé */
    CONFIRMED,
    /** Expédiée : ne peut plus être modifiée ni annulée */
    SHIPPED,
    /** Annulée : le stock a été libéré */
    CANCELLED,
    /** Refusée par inventory-service (article inconnu) */
    REJECTED
}
