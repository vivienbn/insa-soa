package com.ecommerce.inventory.exception;

/** Opération impossible dans l'état actuel (ex. supprimer un article réservé par des commandes). */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
