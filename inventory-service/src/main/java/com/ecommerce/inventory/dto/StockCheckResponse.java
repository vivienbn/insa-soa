package com.ecommerce.inventory.dto;

public record StockCheckResponse(
        String sku,
        int requestedQuantity,
        int availableQuantity,
        boolean inStock
) {
}
