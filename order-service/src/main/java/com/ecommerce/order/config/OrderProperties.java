package com.ecommerce.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Règles métier configurables depuis le Config Server (préfixe "orders").
 * Bean @ConfigurationProperties mutable : il est re-lié à chaud lors d'un
 * POST /actuator/busrefresh (Spring Cloud Bus), sans redémarrer le service.
 */
@Component
@ConfigurationProperties(prefix = "orders")
public class OrderProperties {

    /** Quantité maximale autorisée pour un article dans une commande. */
    private int maxQuantityPerItem = 100;

    public int getMaxQuantityPerItem() {
        return maxQuantityPerItem;
    }

    public void setMaxQuantityPerItem(int maxQuantityPerItem) {
        this.maxQuantityPerItem = maxQuantityPerItem;
    }
}
