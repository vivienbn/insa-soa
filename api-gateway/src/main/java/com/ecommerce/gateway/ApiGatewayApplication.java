package com.ecommerce.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Point d'entrée unique des clients. Les routes (définies dans le Config Server,
 * fichier api-gateway.yml) redirigent vers les services via Eureka (lb://nom-service),
 * avec répartition de charge côté client.
 */
@SpringBootApplication
public class ApiGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(ApiGatewayApplication.class, args);
    }
}
