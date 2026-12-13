package com.ecommerce.inventory.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Enregistre un événement dans l'outbox. Doit être appelé dans la transaction
 * de la modification métier (propagation MANDATORY : échoue sinon).
 */
@Component
public class EventPublisher {

    private final OutboxEventRepository repository;
    private final ObjectMapper objectMapper;

    public EventPublisher(OutboxEventRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void publish(String exchange, String routingKey, Object aggregateId, Object event) {
        try {
            String payload = objectMapper.writeValueAsString(event);
            repository.save(new OutboxEvent(exchange, routingKey, event.getClass().getSimpleName(),
                    String.valueOf(aggregateId), payload));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Sérialisation de l'événement impossible", e);
        }
    }
}
