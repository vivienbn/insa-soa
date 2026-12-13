package com.ecommerce.inventory.messaging;

import com.ecommerce.inventory.messaging.event.OrderEvents.OrderCancelled;
import com.ecommerce.inventory.messaging.event.OrderEvents.OrderPlaced;
import com.ecommerce.inventory.messaging.event.OrderEvents.OrderShipped;
import com.ecommerce.inventory.service.InventoryService;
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
 * Consommateur des événements de commande. Le traitement, l'enregistrement de l'identifiant
 * de l'événement (idempotence) et la réponse publiée via l'outbox forment UNE transaction locale.
 * Une seule file, un seul consommateur : les événements d'une commande sont traités dans l'ordre.
 */
@Component
public class InboundEventHandler {

    private static final Logger log = LoggerFactory.getLogger(InboundEventHandler.class);

    private final InventoryService inventoryService;
    private final ProcessedEventRepository processedEvents;
    private final ObjectMapper objectMapper;

    public InboundEventHandler(InventoryService inventoryService, ProcessedEventRepository processedEvents,
                               ObjectMapper objectMapper) {
        this.inventoryService = inventoryService;
        this.processedEvents = processedEvents;
        this.objectMapper = objectMapper;
    }

    @RabbitListener(queues = RabbitConfig.ORDER_EVENTS_QUEUE)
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
            case RabbitConfig.ORDER_CREATED, RabbitConfig.ORDER_UPDATED ->
                    inventoryService.onOrderPlaced(objectMapper.readValue(body, OrderPlaced.class));
            case RabbitConfig.ORDER_CANCELLED ->
                    inventoryService.onOrderCancelled(objectMapper.readValue(body, OrderCancelled.class));
            case RabbitConfig.ORDER_SHIPPED ->
                    inventoryService.onOrderShipped(objectMapper.readValue(body, OrderShipped.class));
            default -> log.warn("Événement {} avec une clé de routage inconnue ignoré : {}", eventId, routingKey);
        }

        if (eventId != null) {
            processedEvents.save(new ProcessedEvent(eventId));
        }
    }
}
