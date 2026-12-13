package com.ecommerce.inventory.messaging;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /** Événements non publiés, dans leur ordre d'écriture. */
    List<OutboxEvent> findTop100ByPublishedAtIsNullOrderByIdAsc();
}
