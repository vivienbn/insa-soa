package com.ecommerce.order.client;

import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

/** Repli du client inventory-service : voir {@link RemoteErrorTranslator}. */
@Component
public class InventoryClientFallbackFactory implements FallbackFactory<InventoryClient> {

    private final RemoteErrorTranslator translator;

    public InventoryClientFallbackFactory(RemoteErrorTranslator translator) {
        this.translator = translator;
    }

    @Override
    public InventoryClient create(Throwable cause) {
        RuntimeException error = translator.translate("inventory-service", cause);
        return (sku, quantity) -> {
            throw error;
        };
    }
}
