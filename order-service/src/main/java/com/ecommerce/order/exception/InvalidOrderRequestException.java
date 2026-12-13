package com.ecommerce.order.exception;

/** Requête de commande invalide (client inconnu, quantité au-delà de la limite autorisée...). */
public class InvalidOrderRequestException extends RuntimeException {
    public InvalidOrderRequestException(String message) {
        super(message);
    }
}
