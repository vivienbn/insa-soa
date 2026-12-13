package com.ecommerce.order.client.dto;

/** Vue réduite d'un client, telle que renvoyée par customer-service (champs inutiles ignorés). */
public record CustomerResponse(Long id, String firstName, String lastName, String email) {
}
