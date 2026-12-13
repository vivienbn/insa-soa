package com.ecommerce.inventory.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Vérification périodique des commandes en attente d'approvisionnement.
 * Filet de sécurité : un approvisionnement ou une libération de stock les traite déjà immédiatement.
 */
@Component
public class BackOrderScheduler {

    private final InventoryService inventoryService;

    public BackOrderScheduler(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    @Scheduled(fixedDelayString = "${inventory.backorder.check-interval-ms:60000}",
               initialDelayString = "${inventory.backorder.check-interval-ms:60000}")
    public void checkPendingBackOrders() {
        inventoryService.processBackOrders();
    }
}
