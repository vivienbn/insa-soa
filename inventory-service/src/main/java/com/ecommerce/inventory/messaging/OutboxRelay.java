package com.ecommerce.inventory.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Relais de l'outbox : publie sur RabbitMQ les événements pas encore publiés, dans l'ordre.
 * La publication attend l'accusé de réception du broker (publisher confirms) avant de
 * marquer l'événement comme publié : livraison « au moins une fois ».
 * En cas d'échec, on s'arrête pour préserver l'ordre et on réessaie au prochain passage.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final long CONFIRM_TIMEOUT_MS = 5000;

    private final OutboxEventRepository repository;
    private final RabbitTemplate rabbitTemplate;

    public OutboxRelay(OutboxEventRepository repository, RabbitTemplate rabbitTemplate) {
        this.repository = repository;
        this.rabbitTemplate = rabbitTemplate;
    }

    @Scheduled(fixedDelayString = "${outbox.relay.interval-ms:1000}")
    public void publishPendingEvents() {
        List<OutboxEvent> pending = repository.findTop100ByPublishedAtIsNullOrderByIdAsc();
        for (OutboxEvent event : pending) {
            try {
                send(event);
                event.markPublished();
                repository.save(event);
                log.debug("Événement {} publié ({})", event.getEventId(), event.getRoutingKey());
            } catch (Exception e) {
                log.warn("Publication de l'événement {} impossible, nouvel essai plus tard : {}",
                        event.getEventId(), e.getMessage());
                return;
            }
        }
    }

    private void send(OutboxEvent event) {
        Message message = MessageBuilder.withBody(event.getPayload().getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setContentEncoding(StandardCharsets.UTF_8.name())
                .setMessageId(event.getEventId())
                .setType(event.getEventType())
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .build();
        rabbitTemplate.invoke(ops -> {
            ops.send(event.getExchange(), event.getRoutingKey(), message);
            ops.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MS);
            return null;
        });
    }
}
