-- Schéma de customer_db (propriété exclusive de customer-service)

CREATE TABLE customers (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    first_name  VARCHAR(100) NOT NULL,
    last_name   VARCHAR(100) NOT NULL,
    email       VARCHAR(150) NOT NULL,
    phone       VARCHAR(30),
    address     VARCHAR(255),
    city        VARCHAR(100),
    postal_code VARCHAR(20),
    country     VARCHAR(100),
    created_at  DATETIME(6),
    updated_at  DATETIME(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_customers_email UNIQUE (email)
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
