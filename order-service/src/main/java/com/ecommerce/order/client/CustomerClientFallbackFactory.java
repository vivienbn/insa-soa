package com.ecommerce.order.client;

import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

/** Repli du client customer-service : voir {@link RemoteErrorTranslator}. */
@Component
public class CustomerClientFallbackFactory implements FallbackFactory<CustomerClient> {

    private final RemoteErrorTranslator translator;

    public CustomerClientFallbackFactory(RemoteErrorTranslator translator) {
        this.translator = translator;
    }

    @Override
    public CustomerClient create(Throwable cause) {
        RuntimeException error = translator.translate("customer-service", cause);
        return id -> {
            throw error;
        };
    }
}
