-- Schéma de order_db (propriété exclusive de order-service)

CREATE TABLE orders (
    id            BIGINT         NOT NULL AUTO_INCREMENT,
    order_number  VARCHAR(36)    NOT NULL,
    customer_id   BIGINT         NOT NULL,   -- référence logique vers customer-service (pas de FK)
    status        VARCHAR(20)    NOT NULL,
    revision      INT            NOT NULL,
    total_amount  DECIMAL(14, 2) NOT NULL,
    status_reason VARCHAR(500),
    version       BIGINT,
    created_at    DATETIME(6),
    updated_at    DATETIME(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_orders_order_number UNIQUE (order_number)
);

CREATE INDEX idx_orders_customer ON orders (customer_id);
CREATE INDEX idx_orders_status ON orders (status);

CREATE TABLE order_line_items (
    id         BIGINT         NOT NULL AUTO_INCREMENT,
    order_id   BIGINT,
    sku        VARCHAR(64)    NOT NULL,      -- référence logique vers inventory-service
    quantity   INT            NOT NULL,
    unit_price DECIMAL(12, 2),               -- prix historisé, fourni par inventory-service
    PRIMARY KEY (id),
    CONSTRAINT fk_order_line_items_order FOREIGN KEY (order_id) REFERENCES orders (id)
);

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
