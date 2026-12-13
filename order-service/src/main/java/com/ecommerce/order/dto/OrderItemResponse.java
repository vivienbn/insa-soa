package com.ecommerce.order.dto;

import com.ecommerce.order.model.OrderLineItem;

import java.math.BigDecimal;

public record OrderItemResponse(
        String sku,
        Integer quantity,
        BigDecimal unitPrice,
        BigDecimal subTotal
) {
    public static OrderItemResponse from(OrderLineItem item) {
        return new OrderItemResponse(item.getSku(), item.getQuantity(), item.getUnitPrice(), item.getSubTotal());
    }
}
