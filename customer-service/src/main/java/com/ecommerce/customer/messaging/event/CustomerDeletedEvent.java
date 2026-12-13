package com.ecommerce.customer.messaging.event;

/** Publié à la suppression d'un client : order-service annule ses commandes non expédiées. */
public record CustomerDeletedEvent(Long customerId) {
}
