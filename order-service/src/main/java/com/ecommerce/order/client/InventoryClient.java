package com.ecommerce.order.client;

import com.ecommerce.order.client.dto.StockCheckResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Client REST déclaratif vers inventory-service, utilisé uniquement pour la consultation
 * synchrone du stock. La réservation passe, elle, par des événements (saga).
 * - name : nom du service dans Eureka (résolution + load balancing côté client)
 * - fallbackFactory : comportement de repli si le circuit breaker est ouvert ou l'appel échoue.
 */
@FeignClient(name = "inventory-service", fallbackFactory = InventoryClientFallbackFactory.class)
public interface InventoryClient {

    @GetMapping("/api/inventory/check")
    StockCheckResponse checkStock(@RequestParam("sku") String sku, @RequestParam("quantity") int quantity);
}
