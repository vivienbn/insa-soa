# E-commerce — Architecture microservices (Spring Boot / Spring Cloud)

Évolution d'une application e-commerce monolithique (OrderService et InventoryService sur une base
centralisée) vers des microservices indépendants, chacun avec sa propre base, qui communiquent
par REST et par événements RabbitMQ.

> Projet réalisé avec l'aide de **Claude** (Anthropic), via Claude Code : conception, code, tests et documentation.

## Architecture

```
                         Navigateur (frontend) / Postman
                                       │
                               ┌───────▼───────┐        ┌──────────────────┐
                               │  api-gateway  │◄──────►│ discovery-server │  Eureka : annuaire
                               │     :8080     │        │      :8761       │  des services
                               └───┬───┬───┬───┘        └──────────────────┘
                     /api/customers│   │   │/api/inventory
                   ┌───────────────┘   │/api/orders───────────────┐
           ┌───────▼────────┐  ┌───────▼───────┐  REST   ┌────────▼────────┐
           │customer-service│◄─┤ order-service ├────────►│inventory-service│
           │     :8083      │  │     :8081     │         │      :8082      │
           └───┬───────┬────┘  └──┬────────┬───┘         └───┬────────┬────┘
           BDD │       │          │BDD     │                 │BDD     │
         customer_db   │       order_db    │            inventory_db  │
                       └──────────┬────────┴──────────────────────────┘
                          ┌───────▼───────┐            ┌───────────────┐
                          │   RabbitMQ    │◄──────────►│ config-server │  configuration
                          │ :5672 / 15672 │ Cloud Bus  │     :8888     │  centralisée
                          └───────────────┘            └───────────────┘
```

## Rôle des microservices

| Service | Rôle |
|---|---|
| **api-gateway** | Point d'entrée unique : route `/api/**` vers le bon service (trouvé via Eureka) et sert le frontend web. |
| **discovery-server** | Annuaire Eureka : chaque service s'y enregistre et les autres le trouvent par son nom, pas par son adresse. |
| **config-server** | Configuration centralisée de tous les services, rechargeable à chaud (`POST /actuator/busrefresh`). |
| **customer-service** | Clients : inscription, modification, suppression. Sa suppression annule les commandes en cours du client. |
| **inventory-service** | Catalogue (SKU, prix), stock, réservations, commandes en attente d'approvisionnement servies au réassort. |
| **order-service** | Cycle de vie des commandes : CREATED → CONFIRMED / PENDING_STOCK / REJECTED → SHIPPED / CANCELLED. |

## Bases de données : une par service

Chaque service métier possède **sa** base ; aucun service ne lit la base d'un autre (il passe par
son API ou ses événements). Le schéma est créé par **Flyway** (`src/main/resources/db/migration`).

| Base | Service | Contenu | Exécution |
|---|---|---|---|
| `customer_db` | customer-service | clients | Docker : MySQL (port hôte 3309) — local : H2 en mémoire |
| `order_db` | order-service | commandes, lignes | Docker : MySQL (3307) — local : H2 |
| `inventory_db` | inventory-service | articles, réservations | Docker : MySQL (3308) — local : H2 |

Chaque base contient aussi deux tables techniques : `outbox_events` (événements à publier) et
`processed_events` (événements déjà traités, pour ignorer les doublons).

## Rôle de RabbitMQ

1. **Saga de réservation du stock** (chorégraphie, sans appel bloquant entre order et inventory) :
   order-service publie `order.created / updated / cancelled / shipped` ; inventory-service réserve
   ou libère le stock et répond `stock.reserved`, `stock.pending` (rupture) ou `stock.rejected`
   (article inconnu) ; order-service met alors la commande à jour.
2. **Cascade** : customer-service publie `customer.deleted` → order-service annule les commandes.
3. **Spring Cloud Bus** : diffuse à tous les services l'ordre de recharger leur configuration.

Garanties : *Transactional Outbox* (l'événement est écrit dans la même transaction que la donnée,
puis publié par un relais — rien n'est perdu si RabbitMQ est arrêté), consommateurs idempotents,
3 tentatives puis **dead letter queue** (`*.dlq`). Les seuls appels REST synchrones (order →
customer / inventory) sont protégés par un circuit breaker Resilience4j.

## Lancer et tester

```bash
mvn clean package -DskipTests
./scripts/start-app.sh          # Windows (Git Bash) : RabbitMQ en Docker + 6 jars, bases H2
./scripts/start-app-wsl.sh      # même chose depuis WSL           (stop / status pour arrêter / vérifier)
docker compose up --build       # ou tout en Docker, avec les 3 bases MySQL
```

- **Frontend** : http://localhost:8080 — vues Commandes, Inventaire et Clients.
- **Postman** : importer les deux fichiers de `postman/`, choisir l'environnement, lancer les
  dossiers 0, A, B, C avec le Runner ; le dossier D (panne de RabbitMQ, circuit breaker,
  rechargement de configuration) se joue requête par requête.
- **Consoles** : Eureka http://localhost:8761 — RabbitMQ http://localhost:15672 (`ecommerce` / `ecommerce`).
