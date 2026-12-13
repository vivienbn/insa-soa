package com.ecommerce.inventory.messaging;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Topologie RabbitMQ vue par inventory-service.
 * - consomme order.events (order.*)
 * - publie sur inventory.events : stock.reserved, stock.pending, stock.rejected
 * Un message en échec après les nouvelles tentatives part dans une file "dead letter" (.dlq).
 */
@Configuration
public class RabbitConfig {

    public static final String ORDER_EXCHANGE = "order.events";
    public static final String ORDER_CREATED = "order.created";
    public static final String ORDER_UPDATED = "order.updated";
    public static final String ORDER_CANCELLED = "order.cancelled";
    public static final String ORDER_SHIPPED = "order.shipped";

    public static final String INVENTORY_EXCHANGE = "inventory.events";
    public static final String STOCK_RESERVED = "stock.reserved";
    public static final String STOCK_PENDING = "stock.pending";
    public static final String STOCK_REJECTED = "stock.rejected";

    public static final String ORDER_EVENTS_QUEUE = "inventory-service.order-events";
    public static final String DEAD_LETTER_EXCHANGE = "ecommerce.dlx";

    @Bean
    TopicExchange orderExchange() {
        return ExchangeBuilder.topicExchange(ORDER_EXCHANGE).durable(true).build();
    }

    @Bean
    TopicExchange inventoryExchange() {
        return ExchangeBuilder.topicExchange(INVENTORY_EXCHANGE).durable(true).build();
    }

    @Bean
    DirectExchange deadLetterExchange() {
        return ExchangeBuilder.directExchange(DEAD_LETTER_EXCHANGE).durable(true).build();
    }

    @Bean
    Queue orderEventsQueue() {
        return QueueBuilder.durable(ORDER_EVENTS_QUEUE)
                .deadLetterExchange(DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(ORDER_EVENTS_QUEUE)
                .build();
    }

    @Bean
    Binding orderEventsBinding() {
        return BindingBuilder.bind(orderEventsQueue()).to(orderExchange()).with("order.#");
    }

    @Bean
    Queue orderEventsDlq() {
        return QueueBuilder.durable(ORDER_EVENTS_QUEUE + ".dlq").build();
    }

    @Bean
    Binding orderEventsDlqBinding() {
        return BindingBuilder.bind(orderEventsDlq()).to(deadLetterExchange()).with(ORDER_EVENTS_QUEUE);
    }
}
