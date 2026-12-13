package com.ecommerce.customer.messaging;

import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** customer-service publie sur l'exchange customer.events ; il ne consomme rien. */
@Configuration
public class RabbitConfig {

    public static final String CUSTOMER_EXCHANGE = "customer.events";
    public static final String CUSTOMER_DELETED = "customer.deleted";

    @Bean
    TopicExchange customerExchange() {
        return ExchangeBuilder.topicExchange(CUSTOMER_EXCHANGE).durable(true).build();
    }
}
