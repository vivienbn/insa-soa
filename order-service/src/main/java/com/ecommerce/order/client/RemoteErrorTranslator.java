package com.ecommerce.order.client;

import com.ecommerce.order.exception.RemoteServiceException;
import com.ecommerce.order.exception.ServiceUnavailableException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Traduit l'erreur d'un appel Feign, pour les FallbackFactory :
 * - 4xx (ressource inconnue, requête invalide) : erreur fonctionnelle, renvoyée telle quelle ;
 * - panne, timeout ou circuit ouvert : on échoue rapidement avec une 503 au lieu de bloquer.
 */
@Component
public class RemoteErrorTranslator {

    private static final Logger log = LoggerFactory.getLogger(RemoteErrorTranslator.class);

    private final ObjectMapper objectMapper;

    public RemoteErrorTranslator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public RuntimeException translate(String serviceName, Throwable cause) {
        if (cause instanceof FeignException fe && fe.status() >= 400 && fe.status() < 500) {
            return new RemoteServiceException(fe.status(), extractDetail(fe));
        }
        log.error("{} indisponible : {}", serviceName, cause.toString());
        return new ServiceUnavailableException(
                "Le service " + serviceName + " est momentanément indisponible, veuillez réessayer plus tard.", cause);
    }

    /** Récupère le champ "detail" du ProblemDetail renvoyé par le service appelé. */
    private String extractDetail(FeignException fe) {
        try {
            JsonNode body = objectMapper.readTree(fe.contentUTF8());
            if (body != null && body.hasNonNull("detail")) {
                return body.get("detail").asText();
            }
        } catch (Exception ignored) {
            // corps absent ou non JSON
        }
        return fe.getMessage();
    }
}
