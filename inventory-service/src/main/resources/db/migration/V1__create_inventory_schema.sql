-- Schéma de inventory_db (propriété exclusive de inventory-service)

CREATE TABLE products (
    id          BIGINT         NOT NULL AUTO_INCREMENT,
    sku         VARCHAR(64)    NOT NULL,     -- identifiant métier partagé avec order-service
    name        VARCHAR(255)   NOT NULL,
    description VARCHAR(255),
    price       DECIMAL(12, 2) NOT NULL,
    quantity    INT            NOT NULL,
    version     BIGINT,                      -- verrouillage optimiste
    PRIMARY KEY (id),
    CONSTRAINT uk_products_sku UNIQUE (sku)
);

-- Réservations de stock par commande ; les lignes PENDING sont les commandes
-- en attente d'approvisionnement.
CREATE TABLE stock_reservations (
    id             BIGINT      NOT NULL AUTO_INCREMENT,
    order_id       BIGINT      NOT NULL,     -- référence logique vers order-service (pas de FK)
    order_revision INT         NOT NULL,
    sku            VARCHAR(64) NOT NULL,
    quantity       INT         NOT NULL,
    status         VARCHAR(20) NOT NULL,
    created_at     DATETIME(6) NOT NULL,
    updated_at     DATETIME(6),
    PRIMARY KEY (id)
);

CREATE INDEX idx_stock_reservations_order ON stock_reservations (order_id);
CREATE INDEX idx_stock_reservations_status ON stock_reservations (status, created_at);
CREATE INDEX idx_stock_reservations_sku ON stock_reservations (sku, status);

-- Outbox : événements à publier sur RabbitMQ (écrits dans la transaction métier)
CREATE TABLE outbox_events (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    event_id     VARCHAR(36)   NOT NULL,
    exchange     VARCHAR(100)  NOT NULL,
    routing_key  VARCHAR(100)  NOT NULL,
    event_type   VARCHAR(100)  NOT NULL,
    aggregate_id VARCHAR(50)   NOT NULL,
    payload      VARCHAR(4000) NOT NULL,
    created_at   DATETIME(6)   NOT NULL,
    published_at DATETIME(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_outbox_events_event_id UNIQUE (event_id)
);

CREATE INDEX idx_outbox_events_unpublished ON outbox_events (published_at, id);

-- Événements reçus déjà traités (consommateur idempotent)
CREATE TABLE processed_events (
    event_id     VARCHAR(36) NOT NULL,
    processed_at DATETIME(6) NOT NULL,
    PRIMARY KEY (event_id)
);
