package com.ecommerce.inventory.messaging.event;

import java.math.BigDecimal;
import java.util.List;

/**
 * Événements PUBLIÉS par inventory-service (exchange inventory.events), en réponse
 * aux événements de commande ou après un approvisionnement.
 */
public final class InventoryEvents {

    private InventoryEvents() {
    }

    /** Ligne accompagnée du prix unitaire courant (inventory-service est la source de vérité des prix). */
    public record PricedItem(String sku, Integer quantity, BigDecimal unitPrice) {
    }

    public record MissingItem(String sku, Integer requestedQuantity, Integer availableQuantity) {
    }

    /** stock.reserved : tout le stock de la commande est réservé. */
    public record StockReserved(Long orderId, Integer revision, List<PricedItem> items) {
    }

    /** stock.pending : stock insuffisant, rien n'est décrémenté, la commande attend un approvisionnement. */
    public record StockPending(Long orderId, Integer revision, List<PricedItem> items,
                               List<MissingItem> missingItems) {
    }

    /** stock.rejected : la commande contient un article inconnu. */
    public record StockRejected(Long orderId, Integer revision, String reason) {
    }
}
