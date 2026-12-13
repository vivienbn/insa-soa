package com.ecommerce.gateway.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import reactor.core.publisher.Mono;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Sécurité centralisée à la gateway : les jetons JWT émis par Keycloak sont vérifiés ici
 * (signature, expiration, émetteur), une seule fois, avant le routage. Les microservices
 * ne sont pas exposés directement (réseau Docker interne).
 *
 * <ul>
 *   <li>public : frontend (fichiers statiques), catalogue et vérification du stock en lecture, inscription d'un client ;</li>
 *   <li>rôle ADMIN : gestion du stock, liste et suppression des clients, expédition ;</li>
 *   <li>utilisateur authentifié : le reste (commandes, profil client).</li>
 * </ul>
 * Désactivable (gateway.security.enabled=false) pour les tests en local sans Keycloak.
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    @Bean
    @ConditionalOnProperty(name = "gateway.security.enabled", havingValue = "true")
    SecurityWebFilterChain securedFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .authorizeExchange(ex -> ex
                        .pathMatchers("/actuator/health/**", "/eureka/**").permitAll()
                        // Frontend (fichiers statiques) : la connexion se fait ensuite dans la page
                        .pathMatchers(HttpMethod.GET, "/", "/index.html", "/css/**", "/js/**").permitAll()
                        // Catalogue et disponibilité : consultables sans compte
                        .pathMatchers(HttpMethod.GET, "/api/inventory/products", "/api/inventory/products/**",
                                "/api/inventory/check").permitAll()
                        .pathMatchers(HttpMethod.POST, "/api/inventory/check").permitAll()
                        // Inscription d'un nouveau client
                        .pathMatchers(HttpMethod.POST, "/api/customers").permitAll()
                        // Back-office
                        .pathMatchers("/api/inventory/**").hasRole("ADMIN")
                        .pathMatchers(HttpMethod.GET, "/api/customers").hasRole("ADMIN")
                        .pathMatchers(HttpMethod.DELETE, "/api/customers/**").hasRole("ADMIN")
                        .pathMatchers(HttpMethod.PUT, "/api/orders/*/ship").hasRole("ADMIN")
                        .anyExchange().authenticated())
                .oauth2ResourceServer(rs -> rs.jwt(jwt -> jwt.jwtAuthenticationConverter(keycloakRolesConverter())))
                .build();
    }

    /** Vérifie aussi l'émetteur (iss) du jeton, en plus de la signature et de l'expiration. */
    @Bean
    @ConditionalOnProperty(name = "gateway.security.enabled", havingValue = "true")
    ReactiveJwtDecoder jwtDecoder(@Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwkSetUri,
                                  @Value("${gateway.security.issuer}") String issuer) {
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwkSetUri).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        return decoder;
    }

    /** Mode local sans Keycloak : tout est ouvert. */
    @Bean
    @ConditionalOnProperty(name = "gateway.security.enabled", havingValue = "false", matchIfMissing = true)
    SecurityWebFilterChain openFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .authorizeExchange(ex -> ex.anyExchange().permitAll())
                .build();
    }

    /** Les rôles Keycloak (claim realm_access.roles) deviennent des autorités ROLE_xxx. */
    static Converter<Jwt, Mono<AbstractAuthenticationToken>> keycloakRolesConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(SecurityConfig::realmRoles);
        converter.setPrincipalClaimName("preferred_username");
        return new ReactiveJwtAuthenticationConverterAdapter(converter);
    }

    @SuppressWarnings("unchecked")
    static Collection<GrantedAuthority> realmRoles(Jwt jwt) {
        Map<String, Object> realmAccess = jwt.getClaimAsMap("realm_access");
        if (realmAccess == null || !(realmAccess.get("roles") instanceof Collection<?> roles)) {
            return List.of();
        }
        return ((Collection<Object>) roles).stream()
                .map(r -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + r.toString().toUpperCase()))
                .toList();
    }
}
