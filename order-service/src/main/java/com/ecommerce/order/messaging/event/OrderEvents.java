package com.ecommerce.order.messaging.event;

import java.util.List;

/**
 * Événements PUBLIÉS par order-service (exchange order.events).
 * Ce sont des contrats d'échange : inventory-service possède ses propres classes miroirs,
 * aucune bibliothèque n'est partagée entre les services.
 */
public final class OrderEvents {

    private OrderEvents() {
    }

    public record Item(String sku, Integer quantity) {
    }

    /** order.created / order.updated : inventory-service (re)calcule la réservation de la commande. */
    public record OrderPlaced(Long orderId, Integer revision, Long customerId, List<Item> items) {
    }

    /** order.cancelled : inventory-service libère le stock réservé ou annule l'attente. */
    public record OrderCancelled(Long orderId) {
    }

    /** order.shipped : le stock réservé est définitivement consommé. */
    public record OrderShipped(Long orderId) {
    }
}
