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
- **Propriétaire unique de chaque donnée** : le stock appartient à inventory-service, les clients à customer-service.
- **Communication par API** : REST synchrone pour les lectures qui exigent une réponse immédiate,
  **événements asynchrones (RabbitMQ)** pour les processus qui modifient plusieurs services (saga).

---

## 2. Décomposition en microservices

### Microservices métier

| Microservice | Fonctionnalités | Base de données |
|---|---|---|
| **customer-service** :8083 | Enregistrement, consultation, mise à jour et suppression des clients (email unique). La suppression publie `customer.deleted`. | `customer_db` : `customers`, `outbox_events` |
| **order-service** :8081 | Création, mise à jour, annulation, suppression, expédition et consultation des commandes ; vérifie le client (REST → customer-service) ; vérification du stock (REST → inventory-service) ; pilote la réservation du stock par événements | `order_db` : `orders`, `order_line_items`, `outbox_events`, `processed_events` |
| **inventory-service** :8082 | Gestion du stock (ajout, mise à jour, suppression, approvisionnement) ; vérification du stock ; réservation / libération du stock des commandes ; **suivi des commandes en attente d'approvisionnement** | `inventory_db` : `products`, `stock_reservations`, `outbox_events`, `processed_events` |

Trois bases sont nécessaires, une par service : c'est la condition pour qu'ils puissent évoluer,
être déployés et tomber en panne indépendamment.

### Services d'infrastructure

| Service | Technologie | Rôle | Port |
|---|---|---|---|
| **config-server** | Spring Cloud Config (+ Bus) | Configuration centralisée par service et par profil (`local` / `docker`), en mode `native` ou depuis un dépôt **Git** ; rafraîchissement à chaud diffusé par **Spring Cloud Bus** | 8888 |
| **discovery-server** | Netflix Eureka | Annuaire : enregistrement et découverte dynamique des instances | 8761 |
| **api-gateway** | Spring Cloud Gateway + Spring Security | Point d'entrée unique, routage via Eureka (`lb://`), **validation des jetons JWT** et contrôle des rôles | 8080 |
| **rabbitmq** | RabbitMQ | Broker des événements métier (saga) et du bus de configuration | 5672 / 15672 |
| **keycloak** | Keycloak (OAuth2 / OpenID Connect) | Fournisseur d'identité : émet les jetons JWT (realm `ecommerce`) | 8180 |
| **zipkin** | Micrometer Tracing + Zipkin | Traçage distribué (HTTP **et** messages RabbitMQ) | 9411 |
| — | OpenFeign + Resilience4j | Appels REST synchrones avec circuit breaker et repli (503 immédiate) | — |
| — | Flyway | Migrations de schéma versionnées, une série par service | — |

### Schéma d'architecture

```mermaid
flowchart LR
    Client([Client web / mobile]) -->|JWT| GW[API Gateway :8080]
    Client -.->|login| KC[Keycloak :8180]
    GW -.->|clés publiques| KC

    subgraph Infrastructure
        CS[Config Server :8888]
        EU[Eureka :8761]
        ZK[Zipkin :9411]
    end

    GW -->|/api/customers/**| CUS[customer-service :8083]
    GW -->|/api/orders/**| OS[order-service :8081]
    GW -->|/api/inventory/**| IS[inventory-service :8082]

    OS -->|REST : client existe ?| CUS
    OS -->|REST : vérif. stock| IS

    MQ{{RabbitMQ}}
    OS <-->|order.* / stock.*| MQ
    IS <-->|order.* / stock.*| MQ
    CUS -->|customer.deleted| MQ
    CS -->|Spring Cloud Bus| MQ

    CUS --- CDB[(customer_db)]
    OS --- ODB[(order_db)]
    IS --- IDB[(inventory_db)]
```

### Modèle de données (une base par service)

```
customer_db                 order_db                              inventory_db
───────────────────         ─────────────────────────────         ──────────────────────────────
customers                   orders                                products
  id (PK)                     id (PK), order_number (UUID)          id (PK), sku (unique) ◄─ identifiant
  first_name, last_name       customer_id ─ réf. logique ─► clients  name, description, price      métier partagé
  email (unique)              status, status_reason                 quantity, version (verrou optimiste)
  phone, address, city        revision  (n° de version des lignes)
  postal_code, country        total_amount, version (verrou opt.)  stock_reservations
  created_at, updated_at      created_at, updated_at                 id (PK)
                                                                     order_id ─ réf. logique ─► commandes
                            order_line_items                         order_revision, sku, quantity
                              id, order_id (FK), sku, quantity       status (PENDING | RESERVED | SHIPPED
                              unit_price (prix historisé)                    | RELEASED | CANCELLED)

outbox_events (dans chaque base) : événements à publier      processed_events : événements déjà traités
```

Aucune clé étrangère ne traverse les frontières de services : `customer_id`, `sku` et `order_id`
sont des **références logiques**. Les lignes `stock_reservations` au statut `PENDING` constituent les
**commandes en attente d'approvisionnement**.

---

## 3. Interactions entre services

### Saga chorégraphiée de réservation du stock

La commande et le stock vivent dans deux bases distinctes : pas de transaction globale possible.
Chaque étape est une **transaction locale** qui publie un événement ; le service suivant réagit.

```mermaid
sequenceDiagram
    participant C as Client
    participant O as order-service
    participant CU as customer-service
    participant MQ as RabbitMQ
    participant I as inventory-service

    C->>O: POST /api/orders
    O->>CU: GET /api/customers/{id} (Feign + circuit breaker)
    O->>O: TX : commande CREATED + événement order.created dans l'outbox
    O-->>C: 201 Created (statut CREATED)
    O--)MQ: relais de l'outbox : order.created
    MQ--)I: order.created
    alt stock suffisant pour toutes les lignes
        I->>I: TX : stock décrémenté + réservations RESERVED + stock.reserved
    else stock insuffisant
        I->>I: TX : réservations PENDING (rien n'est décrémenté) + stock.pending
    else article inconnu
        I->>I: TX : stock.rejected
    end
    I--)MQ: stock.reserved | stock.pending | stock.rejected
    MQ--)O: réponse
    O->>O: CONFIRMED (avec les prix) | PENDING_STOCK | REJECTED
    C->>O: GET /api/orders/{id} (suivi du statut)
```

```
CREATED ──stock.reserved──► CONFIRMED ──ship──► SHIPPED
   │  └──stock.pending───► PENDING_STOCK ──stock.reserved (après approvisionnement)──► CONFIRMED
   └─────stock.rejected──► REJECTED
CREATED / PENDING_STOCK / CONFIRMED ──cancel──► CANCELLED   (order.cancelled → stock rendu)
```

| Événement | Émetteur | Consommateur | Effet |
|---|---|---|---|
| `order.created` / `order.updated` | order-service | inventory-service | (re)calcul de la réservation, en « tout ou rien » |
| `order.cancelled` | order-service | inventory-service | stock rendu, attente abandonnée, commandes en attente réexaminées |
| `order.shipped` | order-service | inventory-service | réservations consommées (`SHIPPED`) |
| `stock.reserved` | inventory-service | order-service | `CONFIRMED` + prix unitaires historisés |
| `stock.pending` | inventory-service | order-service | `PENDING_STOCK` + détail des manques |
| `stock.rejected` | inventory-service | order-service | `REJECTED` + motif |
| `customer.deleted` | customer-service | order-service | annulation des commandes non expédiées du client |

### Garanties de la messagerie

- **Transactional Outbox** : l'événement est écrit dans `outbox_events` dans la **même transaction**
  que la modification métier. Un relais le publie ensuite (accusé de réception du broker attendu).
  Si RabbitMQ est arrêté, les commandes sont quand même enregistrées et les événements partent
  à son redémarrage : rien n'est perdu.
- **Consommateur idempotent** : la livraison est « au moins une fois » ; l'identifiant de chaque
  événement est mémorisé dans `processed_events` pour ne jamais l'appliquer deux fois.
- **Ordre** : une file et un consommateur par service ; les événements d'une commande sont traités dans l'ordre.
- **Révisions** : chaque modification d'une commande incrémente `revision`. Une réponse portant une
  ancienne révision (commande modifiée ou annulée entre-temps) est ignorée.
- **Dead letter queues** : après 3 tentatives, un message en échec part dans `<file>.dlq`.

### Approvisionnement et commandes en attente

```mermaid
sequenceDiagram
    participant A as Gestionnaire de stock
    participant I as inventory-service
    participant MQ as RabbitMQ
    participant O as order-service

    A->>I: PATCH /api/inventory/products/{sku}/restock?quantity=N
    I->>I: TX : stock += N, parcourt les réservations PENDING (FIFO),<br/>réserve celles désormais servables + stock.reserved
    I--)MQ: stock.reserved
    MQ--)O: stock.reserved
    O->>O: PENDING_STOCK → CONFIRMED
```

Les commandes en attente sont aussi réexaminées quand la quantité d'un article augmente
(`PUT /products/{sku}`), quand une commande est annulée ou modifiée (stock libéré), et toutes les 60 s
par sécurité (`inventory.backorder.check-interval-ms`). Un article réservé ou attendu ne peut être ni
supprimé ni renommé (409).

### Tolérance aux pannes des appels synchrones

Les appels REST d'order-service (client existe ? stock disponible ?) passent par Feign avec un
circuit breaker Resilience4j. Si le service appelé est en panne, la réponse est une **503** ; après
5 échecs, le circuit s'ouvre et la 503 est immédiate (quelques ms) sans solliciter le service.
Les erreurs fonctionnelles (4xx, ex. client inconnu) n'ouvrent pas le circuit.
État : `GET http://localhost:8081/actuator/circuitbreakers`.

---

## 4. Sécurité

Keycloak émet des jetons JWT ; l'**API Gateway** les vérifie (signature, expiration, émetteur)
avant le routage. Dans Docker, seuls la gateway et les outils d'administration sont publiés sur
l'hôte : les microservices métier ne sont pas joignables directement.

| Accès | Routes |
|---|---|
| Public | `GET /api/inventory/products/**`, `GET/POST /api/inventory/check`, `POST /api/customers` (inscription) |
| Rôle `admin` | autres routes `/api/inventory/**` (gestion du stock), `GET /api/customers` (liste), `DELETE /api/customers/**`, `PUT /api/orders/{id}/ship` |
| Authentifié | tout le reste (commandes, fiche client…) |

Utilisateurs du realm `ecommerce` (fichier [keycloak/realm-ecommerce.json](keycloak/realm-ecommerce.json)) :
`admin` / `admin` (rôles admin + user) et `alice` / `alice` (rôle user).

Les anciennes routes internes (`/api/inventory/reservations` en écriture, `/api/orders/{id}/confirm`)
ont disparu : elles sont remplacées par les événements.

En local (profil par défaut), la sécurité est désactivée (`gateway.security.enabled: false`) pour
pouvoir tester sans Keycloak. Pour l'activer en local : `docker compose up -d keycloak`, puis lancer
la gateway avec `SPRING_PROFILES_ACTIVE=secure` (fichier `api-gateway-secure.yml`).

---

## 5. Configuration centralisée

- **Profil `native`** (par défaut) : fichiers de `config-server/src/main/resources/configurations/`.
  En Docker, ce dossier est **monté** dans le conteneur : on peut modifier un fichier sans reconstruire l'image.
- **Profil `git`** : configuration versionnée dans un dépôt Git.
  ```bash
  CONFIG_PROFILE=git CONFIG_GIT_URI=https://github.com/<compte>/ecommerce-microservices.git \
    java -jar config-server/target/config-server-1.0.0.jar
  ```
  (`CONFIG_GIT_BRANCH`, `CONFIG_GIT_SEARCH_PATHS`, `CONFIG_GIT_USERNAME` / `CONFIG_GIT_PASSWORD` en option.)
- **Rafraîchissement à chaud** (Spring Cloud Bus) : modifier par exemple `orders.max-quantity-per-item`
  dans `order-service.yml`, puis :
  ```bash
  curl -X POST http://localhost:8888/actuator/busrefresh
  ```
  Tous les services relisent leur configuration sans redémarrer.

---

## 6. Structure du projet

```
ecommerce-microservices/
├── pom.xml                      POM parent (Spring Boot 3.3.5, Spring Cloud 2023.0.3)
├── docker-compose.yml
├── keycloak/realm-ecommerce.json    realm, client, rôles et utilisateurs de démo
├── config-server/               configuration centralisée (+ bus)
│   └── src/main/resources/configurations/
│       ├── application[-docker].yml        commun : RabbitMQ, JPA/Flyway, tracing, actuator
│       ├── api-gateway[-docker].yml        routes, sécurité
│       ├── customer-service[-docker].yml   BDD
│       ├── order-service[-docker].yml      BDD, Feign, Resilience4j, règles métier
│       └── inventory-service[-docker].yml  BDD
├── discovery-server/            Eureka
├── api-gateway/                 Spring Cloud Gateway + security/SecurityConfig
├── customer-service/   com.ecommerce.customer   controller, service, model, repository, messaging (outbox)
├── order-service/      com.ecommerce.order      controller, service, model, repository,
│                                                client (Feign + fallbacks), messaging (outbox, consommateur, événements)
└── inventory-service/  com.ecommerce.inventory  controller, service (+ BackOrderScheduler), model, repository,
                                                 messaging (outbox, consommateur, événements)
    chaque service métier : src/main/resources/db/migration/  (migrations Flyway + données de démo)
```

---

## 7. Lancer l'application

Prérequis : **JDK 17+**, **Maven 3.9+**, **Docker**.

```bash
mvn clean package            # compile et lance les tests (base H2 réelle, migrations Flyway)
mvn clean package -DskipTests
```

### Option A — Docker Compose (recommandé : une base MySQL par service, RabbitMQ, Keycloak)

```bash
docker compose up --build
```

La pile compte 12 conteneurs. Prévoir au moins 6 à 8 Go disponibles pour Docker.

### Option B — services en local (bases H2 en mémoire, sans sécurité)

RabbitMQ reste nécessaire (événements et bus) :

```bash
docker compose up -d rabbitmq zipkin
```

Puis, chacun dans un terminal :

```bash
java -jar config-server/target/config-server-1.0.0.jar
java -jar discovery-server/target/discovery-server-1.0.0.jar
java -jar customer-service/target/customer-service-1.0.0.jar
java -jar inventory-service/target/inventory-service-1.0.0.jar
java -jar order-service/target/order-service-1.0.0.jar
java -jar api-gateway/target/api-gateway-1.0.0.jar
```

### URLs utiles

| URL | Description |
|---|---|
| http://localhost:8080 | Frontend web + API Gateway (point d'entrée) |
| http://localhost:8761 | Tableau de bord Eureka |
| http://localhost:15672 | Console RabbitMQ (`ecommerce` / `ecommerce`) : files, DLQ, messages |
| http://localhost:8180 | Console Keycloak (`admin` / `admin`) |
| http://localhost:9411 | Traces Zipkin |
| http://localhost:8888/order-service/docker | Configuration servie à order-service |

### Frontend web

Une interface web (HTML/CSS/JavaScript sans framework) est servie par la gateway :
**http://localhost:8080**. Les sources sont dans `api-gateway/src/main/resources/static/`.

| Vue | Contenu |
|---|---|
| **Commandes** (`#orders`) | Liste filtrable (statut, client) avec actualisation automatique : on voit la saga passer de *Créée* à *Confirmée* / *En attente de stock* / *Rejetée*. Création et modification (nouvelle révision), annulation, expédition, suppression, vérification du stock. |
| **Inventaire** (`#inventory`) | Articles (création, modification, suppression, approvisionnement en ligne), commandes en attente (backorders) avec le bouton « Traiter maintenant », réservations filtrables par commande et statut, vérification du stock. |
| **Clients** (`#customers`) | Inscription, modification, suppression (la suppression annule les commandes non expédiées du client). |

Connexion : en Option A (sécurité active), utiliser le formulaire en haut à droite
(`admin`/`admin` pour tout faire, `alice`/`alice` pour un simple utilisateur, qui reçoit 403
sur l'inventaire). Le jeton est demandé directement à Keycloak (`http://localhost:8180`) et
conservé dans l'onglet (sessionStorage). En Option B (sécurité désactivée), aucune connexion
n'est nécessaire.

### Démonstration avec Postman

Le dossier `postman/` contient :

- `ecommerce-scenario.postman_collection.json` : le scénario de la section 9, requête par requête,
  avec des tests automatiques et des pauses pour laisser la saga s'exécuter ;
- `ecommerce-local.postman_environment.json` : les URLs (gateway, config server, Eureka,
  Keycloak, RabbitMQ, Zipkin), le délai d'attente `asyncDelayMs` et les variables capturées
  (identifiants de commandes, jetons).

Utilisation : *Import* des deux fichiers, sélectionner l'environnement « ecommerce-local », puis :

| Dossier | Contenu | Mode |
|---|---|---|
| 0 | Vérifications du démarrage (gateway, Eureka, config) | Runner |
| A, B, C | Clients, stock, commandes et saga | Runner, dans l'ordre (ou requête par requête pour la démo) |
| D | Bus de configuration, outbox, circuit breaker, RabbitMQ/Zipkin | Manuel : chaque requête indique l'action à faire à côté (modifier un fichier, arrêter RabbitMQ…) |
| S | Sécurité (jetons Keycloak, 401/403/200) | Option A uniquement (ou `SPRING_PROFILES_ACTIVE=secure` sur la gateway) |

En ligne de commande : `npx newman run postman/ecommerce-scenario.postman_collection.json -e postman/ecommerce-local.postman_environment.json --folder "0 - Vérifications du démarrage"` (répéter `--folder` pour A, B et C).

---

## 8. API

Toutes les routes passent par la gateway (`http://localhost:8080`). Erreurs au format RFC 7807
(`application/problem+json`).

### customer-service

| Méthode | Route | Fonctionnalité |
|---|---|---|
| POST | `/api/customers` | Enregistrer un client |
| GET | `/api/customers?email=` | Lister / rechercher par email |
| GET | `/api/customers/{id}` | Consulter un client |
| PUT | `/api/customers/{id}` | Mettre à jour un client |
| DELETE | `/api/customers/{id}` | Supprimer (annule ses commandes non expédiées) |

### order-service

| Méthode | Route | Fonctionnalité |
|---|---|---|
| POST | `/api/orders` | Créer une commande (statut initial `CREATED`, réservation asynchrone) |
| GET | `/api/orders?customerId=&status=` | Lister / filtrer les commandes |
| GET | `/api/orders/{id}` | Consulter une commande (statut, motif, total) |
| PUT | `/api/orders/{id}` | Modifier les lignes / le client (nouvelle révision) |
| PUT | `/api/orders/{id}/cancel` | Annuler (libère le stock) |
| PUT | `/api/orders/{id}/ship` | Expédier une commande confirmée |
| DELETE | `/api/orders/{id}` | Supprimer (libère le stock si nécessaire) |
| GET | `/api/orders/stock-check?sku=X&quantity=N` | Vérifier le stock (interroge inventory-service) |

### inventory-service

| Méthode | Route | Fonctionnalité |
|---|---|---|
| GET | `/api/inventory/products` | Lister les articles |
| GET | `/api/inventory/products/{sku}` | Consulter un article |
| POST | `/api/inventory/products` | Ajouter un article |
| PUT | `/api/inventory/products/{sku}` | Mettre à jour un article |
| DELETE | `/api/inventory/products/{sku}` | Supprimer un article (409 s'il est réservé ou attendu) |
| PATCH | `/api/inventory/products/{sku}/restock?quantity=N` | Approvisionner (+ traitement des commandes en attente) |
| GET | `/api/inventory/check?sku=X&quantity=N` | Vérifier le stock d'un article |
| POST | `/api/inventory/check` | Vérifier le stock d'une liste `[{sku, quantity}]` |
| GET | `/api/inventory/backorders` | Commandes en attente d'approvisionnement |
| POST | `/api/inventory/backorders/process` | Forcer la vérification des commandes en attente |
| GET | `/api/inventory/reservations?orderId=&status=` | Consulter les réservations de stock |

---

## 9. Scénario de test

Données de démo — clients : `1` Alice, `2` Bruno. Stock : `LAPTOP-001` (10), `PHONE-001` (25),
`MOUSE-001` (100), `SCREEN-001` (**0**).

Avec Docker Compose, obtenir d'abord un jeton (le passer ensuite dans chaque requête avec
`-H "Authorization: Bearer $TOKEN"`) :

```bash
TOKEN=$(curl -s -X POST http://localhost:8180/realms/ecommerce/protocol/openid-connect/token \
  -d grant_type=password -d client_id=ecommerce-client -d username=admin -d password=admin | jq -r .access_token)
```

```bash
G=http://localhost:8080
# 1. Commande servie immédiatement → CREATED puis CONFIRMED (avec prix et total)
curl -X POST $G/api/orders -H "Content-Type: application/json" \
  -d '{"customerId":1,"items":[{"sku":"LAPTOP-001","quantity":2},{"sku":"MOUSE-001","quantity":1}]}'
curl $G/api/orders/1

# 2. Article en rupture → PENDING_STOCK, visible côté inventaire
curl -X POST $G/api/orders -H "Content-Type: application/json" \
  -d '{"customerId":2,"items":[{"sku":"SCREEN-001","quantity":3}]}'
curl $G/api/inventory/backorders

# 3. Approvisionnement → la commande 2 passe automatiquement à CONFIRMED
curl -X PATCH "$G/api/inventory/products/SCREEN-001/restock?quantity=5"
curl $G/api/orders/2

# 4. SKU inconnu → REJECTED ; client inconnu → 400 immédiate
curl -X POST $G/api/orders -H "Content-Type: application/json" -d '{"customerId":1,"items":[{"sku":"XXX","quantity":1}]}'
curl -X POST $G/api/orders -H "Content-Type: application/json" -d '{"customerId":999,"items":[{"sku":"LAPTOP-001","quantity":1}]}'

# 5. Modification puis annulation → le stock est restitué
curl -X PUT $G/api/orders/1 -H "Content-Type: application/json" -d '{"customerId":1,"items":[{"sku":"LAPTOP-001","quantity":3}]}'
curl -X PUT $G/api/orders/1/cancel
curl $G/api/inventory/products/LAPTOP-001

# 6. Suppression d'un client → ses commandes non expédiées sont annulées
curl -X DELETE $G/api/customers/2

# 7. Résilience : arrêter RabbitMQ, créer une commande (reste CREATED), redémarrer RabbitMQ → CONFIRMED
docker compose stop rabbitmq   # ... puis docker compose start rabbitmq
```

---

## 10. Limites restantes et évolutions possibles

- **Autorisation fine** : un utilisateur authentifié voit toutes les commandes. Il faudrait relier
  le compte Keycloak au client (`customerId`) et filtrer par propriétaire.
- **Confiance réseau** : les services font confiance à la gateway. En « zero trust », chaque
  service validerait aussi le JWT, et les communications seraient chiffrées (mTLS).
- **Purge** : les tables `outbox_events` (publiés) et `processed_events` grossissent ; une tâche
  de purge périodique serait nécessaire.
- **Haute disponibilité** : RabbitMQ, Keycloak et Eureka tournent en une seule instance.
  Avec plusieurs instances d'un service, le relais de l'outbox devrait être verrouillé
  (ex. `SELECT … FOR UPDATE SKIP LOCKED` ou ShedLock) pour garder l'ordre de publication.
- **Course client / commande** : si un client est supprimé pendant qu'une commande est en cours
  d'enregistrement, celle-ci peut échapper à l'annulation automatique.
