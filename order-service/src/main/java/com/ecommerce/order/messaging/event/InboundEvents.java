package com.ecommerce.order.messaging.event;

import java.math.BigDecimal;
import java.util.List;

/** Événements CONSOMMÉS par order-service (publiés par inventory-service et customer-service). */
public final class InboundEvents {

    private InboundEvents() {
    }

    public record PricedItem(String sku, Integer quantity, BigDecimal unitPrice) {
    }

    public record MissingItem(String sku, Integer requestedQuantity, Integer availableQuantity) {
    }

    /** stock.reserved : tout le stock de la commande est réservé. */
    public record StockReserved(Long orderId, Integer revision, List<PricedItem> items) {
    }

    /** stock.pending : stock insuffisant, la commande attend un approvisionnement. */
    public record StockPending(Long orderId, Integer revision, List<PricedItem> items,
                               List<MissingItem> missingItems) {
    }

    /** stock.rejected : la commande ne peut pas être servie (article inconnu). */
    public record StockRejected(Long orderId, Integer revision, String reason) {
    }

    /** customer.deleted : le client n'existe plus. */
    public record CustomerDeleted(Long customerId) {
    }
}
