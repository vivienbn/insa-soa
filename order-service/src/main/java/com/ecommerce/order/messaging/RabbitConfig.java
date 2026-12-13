package com.ecommerce.order.messaging;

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
 * Topologie RabbitMQ vue par order-service.
 * - publie sur order.events : order.created, order.updated, order.cancelled, order.shipped
 * - consomme inventory.events (stock.*) et customer.events (customer.deleted)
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

    public static final String CUSTOMER_EXCHANGE = "customer.events";
    public static final String CUSTOMER_DELETED = "customer.deleted";

    public static final String INVENTORY_EVENTS_QUEUE = "order-service.inventory-events";
    public static final String CUSTOMER_EVENTS_QUEUE = "order-service.customer-events";

    public static final String DEAD_LETTER_EXCHANGE = "ecommerce.dlx";

    // ---------------- Exchanges ----------------

    @Bean
    TopicExchange orderExchange() {
        return ExchangeBuilder.topicExchange(ORDER_EXCHANGE).durable(true).build();
    }

    @Bean
    TopicExchange inventoryExchange() {
        return ExchangeBuilder.topicExchange(INVENTORY_EXCHANGE).durable(true).build();
    }

    @Bean
    TopicExchange customerExchange() {
        return ExchangeBuilder.topicExchange(CUSTOMER_EXCHANGE).durable(true).build();
    }

    @Bean
    DirectExchange deadLetterExchange() {
        return ExchangeBuilder.directExchange(DEAD_LETTER_EXCHANGE).durable(true).build();
    }

    // ---------------- Événements d'inventory-service ----------------

    @Bean
    Queue inventoryEventsQueue() {
        return withDeadLetter(INVENTORY_EVENTS_QUEUE);
    }

    @Bean
    Binding inventoryEventsBinding() {
        return BindingBuilder.bind(inventoryEventsQueue()).to(inventoryExchange()).with("stock.#");
    }

    @Bean
    Queue inventoryEventsDlq() {
        return QueueBuilder.durable(INVENTORY_EVENTS_QUEUE + ".dlq").build();
    }

    @Bean
    Binding inventoryEventsDlqBinding() {
        return BindingBuilder.bind(inventoryEventsDlq()).to(deadLetterExchange()).with(INVENTORY_EVENTS_QUEUE);
    }

    // ---------------- Événements de customer-service ----------------

    @Bean
    Queue customerEventsQueue() {
        return withDeadLetter(CUSTOMER_EVENTS_QUEUE);
    }

    @Bean
    Binding customerEventsBinding() {
        return BindingBuilder.bind(customerEventsQueue()).to(customerExchange()).with(CUSTOMER_DELETED);
    }

    @Bean
    Queue customerEventsDlq() {
        return QueueBuilder.durable(CUSTOMER_EVENTS_QUEUE + ".dlq").build();
    }

    @Bean
    Binding customerEventsDlqBinding() {
        return BindingBuilder.bind(customerEventsDlq()).to(deadLetterExchange()).with(CUSTOMER_EVENTS_QUEUE);
    }

    private static Queue withDeadLetter(String name) {
        return QueueBuilder.durable(name)
                .deadLetterExchange(DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(name)
                .build();
    }
}
