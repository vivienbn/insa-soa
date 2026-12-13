package com.ecommerce.inventory.repository;

import com.ecommerce.inventory.model.ReservationStatus;
import com.ecommerce.inventory.model.StockReservation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface StockReservationRepository extends JpaRepository<StockReservation, Long> {

    /** File d'attente des commandes à approvisionner, la plus ancienne d'abord (FIFO). */
    List<StockReservation> findByStatusOrderByCreatedAtAscIdAsc(ReservationStatus status);

    List<StockReservation> findByOrderIdOrderByIdAsc(Long orderId);

    List<StockReservation> findByOrderIdAndStatusIn(Long orderId, Collection<ReservationStatus> statuses);

    boolean existsBySkuAndStatusIn(String sku, Collection<ReservationStatus> statuses);
}
