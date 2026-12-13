package com.ecommerce.order.exception;

/** Erreur fonctionnelle (4xx) renvoyée par un autre microservice, ex. article ou client inconnu. */
public class RemoteServiceException extends RuntimeException {

    private final int status;

    public RemoteServiceException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int getStatus() {
        return status;
    }
}
