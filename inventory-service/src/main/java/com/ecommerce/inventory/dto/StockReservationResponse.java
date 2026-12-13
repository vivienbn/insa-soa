package com.ecommerce.inventory.dto;

import com.ecommerce.inventory.model.ReservationStatus;
import com.ecommerce.inventory.model.StockReservation;

import java.time.LocalDateTime;

public record StockReservationResponse(
        Long id,
        Long orderId,
        Integer orderRevision,
        String sku,
        Integer quantity,
        ReservationStatus status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public static StockReservationResponse from(StockReservation r) {
        return new StockReservationResponse(r.getId(), r.getOrderId(), r.getOrderRevision(), r.getSku(),
                r.getQuantity(), r.getStatus(), r.getCreatedAt(), r.getUpdatedAt());
    }
}
