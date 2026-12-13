package com.ecommerce.inventory.messaging.event;

import java.util.List;

/** Événements CONSOMMÉS par inventory-service (publiés par order-service). */
public final class OrderEvents {

    private OrderEvents() {
    }

    public record Item(String sku, Integer quantity) {
    }

    /** order.created / order.updated */
    public record OrderPlaced(Long orderId, Integer revision, Long customerId, List<Item> items) {
    }

    /** order.cancelled */
    public record OrderCancelled(Long orderId) {
    }

    /** order.shipped */
    public record OrderShipped(Long orderId) {
    }
}
