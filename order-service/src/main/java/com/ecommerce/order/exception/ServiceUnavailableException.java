package com.ecommerce.order.exception;

/** Un microservice appelé est en panne, trop lent ou son circuit breaker est ouvert. */
public class ServiceUnavailableException extends RuntimeException {
    public ServiceUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
