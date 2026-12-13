package com.ecommerce.order.client.dto;

public record StockCheckResponse(String sku, int requestedQuantity, int availableQuantity, boolean inStock) {
}
