# E-commerce — Architecture microservices (Spring Boot / Spring Cloud)

Évolution d'une application e-commerce dont **OrderService** et **InventoryService** partageaient
une base de données centralisée, vers une architecture microservices complète.

---

## 1. Analyse de l'existant

| Problème de l'architecture initiale | Conséquence |
|---|---|
| Base de données centralisée partagée | Couplage fort : un changement de schéma casse les deux services ; impossible de les déployer/faire évoluer indépendamment |
| OrderService gère aussi les **clients** | Deux responsabilités (contextes métier) dans un même service |
| « Vérification du stock » présente dans les **deux** services | Logique dupliquée, risque d'incohérence : un seul service doit être propriétaire du stock |

Principes appliqués :
- **Un microservice = un contexte métier** (Single Responsibility / Bounded Context).
- **Database per Service** : chaque service possède sa base ; aucun service ne lit la base d'un autre.
- **Communication uniquement par API** (REST synchrone ici).
- **Propriétaire unique de chaque donnée** : le stock appartient à inventory-service ; order-service l'interroge.

---

## 2. Décomposition en microservices

### Microservices métier

| Microservice | Fonctionnalités | Base de données | Statut |
|---|---|---|---|
| **customer-service** | Enregistrement, mise à jour, suppression et consultation des clients | `customer_db` : table `customers` (id, nom, prénom, email unique, téléphone, adresse) | Conçu (extrait de l'ancien OrderService) — non implémenté |
| **order-service** | Création, mise à jour, annulation, suppression, expédition et consultation des commandes ; vérification du stock **par délégation** à inventory-service ; confirmation des commandes approvisionnées | `order_db` : tables `orders`, `order_line_items` | **Implémenté** |
| **inventory-service** | Gestion du stock (ajout, mise à jour, suppression d'articles, approvisionnement) ; vérification du stock ; réservation/libération du stock des commandes ; **suivi des commandes en attente d'approvisionnement** | `inventory_db` : tables `products`, `back_orders` | **Implémenté** |

### Services d'infrastructure

| Service | Technologie | Rôle | Port |
|---|---|---|---|
| **config-server** | Spring Cloud Config | Configuration centralisée de tous les services (par service et par profil `local`/`docker`) | 8888 |
| **discovery-server** | Netflix Eureka | Annuaire : enregistrement et découverte dynamique des instances | 8761 |
| **api-gateway** | Spring Cloud Gateway | Point d'entrée unique, routage vers les services via Eureka (`lb://`), répartition de charge | 8080 |
| **zipkin** | Micrometer Tracing + Zipkin | Traçage distribué des requêtes inter-services | 9411 |
| — | OpenFeign | Client REST déclaratif entre services (résolu par Eureka) | — |
| — | Resilience4j | Circuit breaker + time limiter sur les appels order → inventory | — |

### Schéma d'architecture

```mermaid
flowchart LR
    Client([Client web / mobile]) --> GW[API Gateway :8080]

    subgraph Infrastructure
        CS[Config Server :8888]
        EU[Eureka :8761]
        ZK[Zipkin :9411]
    end

    GW -->|/api/orders/**| OS[order-service :8081]
    GW -->|/api/inventory/**| IS[inventory-service :8082]
    GW -.->|/api/customers/**| CUS[customer-service :8083<br/>conçu]

    OS -->|Feign + Circuit Breaker<br/>vérif. / réservation / libération| IS
    IS -->|Feign : confirmation<br/>commande approvisionnée| OS
    OS -.->|validation client| CUS

    OS --- ODB[(order_db)]
    IS --- IDB[(inventory_db)]
    CUS --- CDB[(customer_db)]

    OS & IS & GW -. config .-> CS
    OS & IS & GW -. enregistrement .-> EU
```

### Modèle de données (une base par service)

```
order_db                                  inventory_db
────────────────────────────              ─────────────────────────────
orders                                    products
  id (PK)                                   id (PK)
  order_number (UUID, unique)               sku (unique)  ◄── identifiant métier partagé
  customer_id  ── réf. logique ──► customer-service        name, description
  status (CREATED | PENDING_STOCK |         price
          CONFIRMED | SHIPPED | CANCELLED)  quantity
  total_amount                              version (verrou optimiste)
  created_at, updated_at
                                          back_orders  (commandes en attente d'appro.)
order_line_items                            id (PK)
  id (PK)                                   order_id  ── réf. logique ──► order-service
  order_id (FK → orders)                    sku, quantity
  sku  ── réf. logique ──► inventory        status (PENDING | FULFILLED | CANCELLED)
  quantity, unit_price (prix historisé)     created_at, updated_at
```

Aucune clé étrangère ne traverse les frontières de services : `customer_id`, `sku` et `order_id`
sont des **références logiques**.

---

## 3. Interactions entre services

### Création d'une commande

```mermaid
sequenceDiagram
    participant C as Client
    participant G as API Gateway
    participant O as order-service
    participant I as inventory-service

    C->>G: POST /api/orders
    G->>O: (lb://order-service)
    O->>O: enregistre la commande (CREATED)
    O->>I: POST /api/inventory/reservations
    alt stock suffisant pour toutes les lignes
        I->>I: décrémente le stock
        I-->>O: reserved = true + prix
        O->>O: statut CONFIRMED
    else stock insuffisant
        I->>I: enregistre un back order (rien n'est décrémenté)
        I-->>O: reserved = false + articles manquants
        O->>O: statut PENDING_STOCK
    end
    O-->>C: 201 Created
```

### Approvisionnement et commandes en attente

```mermaid
sequenceDiagram
    participant A as Gestionnaire de stock
    participant I as inventory-service
    participant O as order-service

    A->>I: PATCH /api/inventory/products/{sku}/restock?quantity=N
    I->>I: stock += N
    I->>I: parcourt les back orders PENDING (FIFO)<br/>réserve ceux désormais servables
    I->>O: PUT /api/orders/{id}/confirm
    O->>O: PENDING_STOCK → CONFIRMED
```

La vérification est aussi **planifiée** (toutes les 60 s, réglable via `inventory.backorder.check-interval-ms`)
et peut être déclenchée manuellement (`POST /api/inventory/backorders/process`).
L'annulation ou la modification d'une commande libère son stock, ce qui peut débloquer d'autres commandes en attente.

### Tolérance aux pannes

Si inventory-service est indisponible (panne, timeout, circuit ouvert), le `FallbackFactory` d'order-service
renvoie immédiatement une **503** et la transaction locale est annulée : aucune commande n'est créée sans
réservation. Les erreurs fonctionnelles (4xx, ex. SKU inconnu) sont renvoyées au client et n'ouvrent pas le circuit.
État du circuit : `GET http://localhost:8081/actuator/health` et `/actuator/circuitbreakers`.

---

## 4. Structure du projet

```
ecommerce-microservices/
├── pom.xml                      POM parent (Spring Boot 3.3.5, Spring Cloud 2023.0.3)
├── docker-compose.yml
├── config-server/               configuration centralisée
│   └── src/main/resources/configurations/
│       ├── application.yml            commun à tous les services
│       ├── application-docker.yml     surcharges Docker
│       ├── api-gateway[-docker].yml   routes
│       ├── order-service[-docker].yml BDD, Feign, Resilience4j
│       └── inventory-service[-docker].yml
├── discovery-server/            Eureka
├── api-gateway/                 Spring Cloud Gateway
├── inventory-service/
│   └── com.ecommerce.inventory
│       ├── controller/          InventoryController
│       ├── service/             InventoryService, OrderNotifier, BackOrderScheduler
│       ├── model/               Product, BackOrder, BackOrderStatus
│       ├── repository/          Spring Data JPA
│       ├── client/              OrderClient (Feign)
│       ├── dto/  exception/  config/ (jeu de données de démo)
└── order-service/
    └── com.ecommerce.order
        ├── controller/          OrderController
        ├── service/             OrderService
        ├── model/               Order, OrderLineItem, OrderStatus
        ├── repository/
        ├── client/              InventoryClient (Feign) + FallbackFactory
        └── dto/  exception/
```

---

## 5. Lancer l'application

Prérequis : **JDK 17+**, **Maven 3.9+** (et Docker pour l'option B).

```bash
mvn clean package -DskipTests
```

### Option A — en local (bases H2 en mémoire, sans Docker)

Démarrer dans cet ordre, chacun dans un terminal :

```bash
java -jar config-server/target/config-server-1.0.0.jar
java -jar discovery-server/target/discovery-server-1.0.0.jar
java -jar inventory-service/target/inventory-service-1.0.0.jar
java -jar order-service/target/order-service-1.0.0.jar
java -jar api-gateway/target/api-gateway-1.0.0.jar
```

(ou `mvn spring-boot:run` dans chaque module). Zipkin est facultatif :
`docker run -d -p 9411:9411 openzipkin/zipkin`.

### Option B — Docker Compose (une base MySQL par service)

```bash
docker compose up --build
```

Les services réessaient automatiquement de joindre le Config Server au démarrage.

### URLs utiles

| URL | Description |
|---|---|
| http://localhost:8761 | Tableau de bord Eureka (services enregistrés) |
| http://localhost:8080 | API Gateway (point d'entrée) |
| http://localhost:8888/order-service/default | Configuration servie à order-service |
| http://localhost:9411 | Traces Zipkin |
| http://localhost:8082/h2-console | Console H2 d'inventory (mode local, JDBC `jdbc:h2:mem:inventory_db`) |

---

## 6. API

Toutes les routes passent par la gateway (`http://localhost:8080`).

### inventory-service

| Méthode | Route | Fonctionnalité |
|---|---|---|
| GET | `/api/inventory/products` | Lister les articles |
| GET | `/api/inventory/products/{sku}` | Consulter un article |
| POST | `/api/inventory/products` | Ajouter un article |
| PUT | `/api/inventory/products/{sku}` | Mettre à jour un article |
| DELETE | `/api/inventory/products/{sku}` | Supprimer un article |
| PATCH | `/api/inventory/products/{sku}/restock?quantity=N` | Approvisionner (+ traitement des commandes en attente) |
| GET | `/api/inventory/check?sku=X&quantity=N` | Vérifier le stock d'un article |
| POST | `/api/inventory/check` | Vérifier le stock d'une liste `[{sku, quantity}]` |
| GET | `/api/inventory/backorders?status=PENDING` | Commandes en attente d'approvisionnement |
| POST | `/api/inventory/backorders/process` | Forcer la vérification des commandes en attente |
| POST | `/api/inventory/reservations` | *(interne)* Réserver le stock d'une commande |
| POST | `/api/inventory/reservations/release` | *(interne)* Libérer le stock d'une commande |

### order-service

| Méthode | Route | Fonctionnalité |
|---|---|---|
| POST | `/api/orders` | Créer une commande |
| GET | `/api/orders?customerId=&status=` | Lister / filtrer les commandes |
| GET | `/api/orders/{id}` | Consulter une commande |
| PUT | `/api/orders/{id}` | Mettre à jour une commande (lignes, client) |
| PUT | `/api/orders/{id}/cancel` | Annuler (libère le stock) |
| PUT | `/api/orders/{id}/ship` | Expédier |
| DELETE | `/api/orders/{id}` | Supprimer (libère le stock si nécessaire) |
| GET | `/api/orders/stock-check?sku=X&quantity=N` | Vérifier le stock (délégué à inventory-service) |
| PUT | `/api/orders/{id}/confirm` | *(interne)* Confirmation après approvisionnement |

Les erreurs sont renvoyées au format RFC 7807 (`application/problem+json`).

---

## 7. Scénario de test

Données de démo d'inventory : `LAPTOP-001` (10), `PHONE-001` (25), `MOUSE-001` (100), `SCREEN-001` (**0**).

```bash
# 1. Stock disponible
curl "http://localhost:8080/api/inventory/check?sku=LAPTOP-001&quantity=2"

# 2. Commande servie immédiatement → CONFIRMED
curl -X POST http://localhost:8080/api/orders -H "Content-Type: application/json" \
  -d '{"customerId":1,"items":[{"sku":"LAPTOP-001","quantity":2},{"sku":"MOUSE-001","quantity":1}]}'

# 3. Commande sur un article en rupture → PENDING_STOCK
curl -X POST http://localhost:8080/api/orders -H "Content-Type: application/json" \
  -d '{"customerId":2,"items":[{"sku":"SCREEN-001","quantity":3}]}'

# 4. Commandes en attente d'approvisionnement
curl http://localhost:8080/api/inventory/backorders

# 5. Approvisionnement → la commande 2 passe automatiquement à CONFIRMED
curl -X PATCH "http://localhost:8080/api/inventory/products/SCREEN-001/restock?quantity=5"
curl http://localhost:8080/api/orders/2

# 6. Annulation → le stock est restitué
curl -X PUT http://localhost:8080/api/orders/1/cancel
curl http://localhost:8080/api/inventory/products/LAPTOP-001

# 7. SKU inconnu → 400
curl -X POST http://localhost:8080/api/orders -H "Content-Type: application/json" \
  -d '{"customerId":1,"items":[{"sku":"XXX","quantity":1}]}'

# 8. Résilience : arrêter inventory-service puis recréer une commande → 503 immédiate
```

---

## 8. Limites et évolutions

- **Cohérence distribuée** : la réservation (inventory) et l'enregistrement de la commande (order) sont dans deux
  bases distinctes ; il n'y a pas de transaction globale. La version actuelle compense simplement (rollback local
  si l'inventaire échoue). En production, on mettrait en œuvre le **pattern Saga** avec un broker
  (Kafka/RabbitMQ) et le **pattern Outbox** pour publier les événements `OrderCreated`, `StockReserved`,
  `StockReplenished`… de façon fiable, au lieu des appels REST synchrones et du callback de confirmation.
- **customer-service** : à implémenter sur le même modèle ; order-service validerait alors `customerId` via un
  client Feign avant de créer la commande.
- **Sécurité** : authentification OAuth2/JWT (ex. Keycloak) vérifiée par la gateway ; les routes internes
  (`/reservations`, `/confirm`) ne devraient pas être exposées publiquement.
- **Config Server** : passer du profil `native` à un dépôt Git versionné ; ajouter Spring Cloud Bus pour le
  rafraîchissement à chaud.
- **Schéma** : remplacer `ddl-auto: update` par des migrations Flyway/Liquibase.
