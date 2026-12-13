package com.ecommerce.order.messaging;

import com.ecommerce.order.messaging.event.InboundEvents.CustomerDeleted;
import com.ecommerce.order.messaging.event.InboundEvents.StockPending;
import com.ecommerce.order.messaging.event.InboundEvents.StockRejected;
import com.ecommerce.order.messaging.event.InboundEvents.StockReserved;
import com.ecommerce.order.service.OrderService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;

/**
 * Consommateur des événements d'inventory-service et de customer-service.
 * Le traitement, l'enregistrement de l'identifiant de l'événement (idempotence) et les
 * éventuels événements publiés en réaction (outbox) forment UNE seule transaction locale.
 */
@Component
public class InboundEventHandler {

    private static final Logger log = LoggerFactory.getLogger(InboundEventHandler.class);

    private final OrderService orderService;
    private final ProcessedEventRepository processedEvents;
    private final ObjectMapper objectMapper;

    public InboundEventHandler(OrderService orderService, ProcessedEventRepository processedEvents,
                               ObjectMapper objectMapper) {
        this.orderService = orderService;
        this.processedEvents = processedEvents;
        this.objectMapper = objectMapper;
    }

    @RabbitListener(queues = {RabbitConfig.INVENTORY_EVENTS_QUEUE, RabbitConfig.CUSTOMER_EVENTS_QUEUE})
    @Transactional
    public void onMessage(Message message) throws IOException {
        MessageProperties props = message.getMessageProperties();
        String eventId = props.getMessageId();
        String routingKey = props.getReceivedRoutingKey();

        if (eventId != null && processedEvents.existsById(eventId)) {
            log.info("Événement {} ({}) déjà traité : ignoré", eventId, routingKey);
            return;
        }

        byte[] body = message.getBody();
        switch (routingKey) {
            case RabbitConfig.STOCK_RESERVED -> orderService.onStockReserved(read(body, StockReserved.class));
            case RabbitConfig.STOCK_PENDING -> orderService.onStockPending(read(body, StockPending.class));
            case RabbitConfig.STOCK_REJECTED -> orderService.onStockRejected(read(body, StockRejected.class));
            case RabbitConfig.CUSTOMER_DELETED -> orderService.onCustomerDeleted(read(body, CustomerDeleted.class));
            default -> log.warn("Événement {} avec une clé de routage inconnue ignoré : {}", eventId, routingKey);
        }

        if (eventId != null) {
            processedEvents.save(new ProcessedEvent(eventId));
        }
    }

    private <T> T read(byte[] body, Class<T> type) throws IOException {
        return objectMapper.readValue(body, type);
    }
}
