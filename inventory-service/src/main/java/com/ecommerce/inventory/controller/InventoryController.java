package com.ecommerce.inventory.controller;

import com.ecommerce.inventory.dto.OrderItemDto;
import com.ecommerce.inventory.dto.ProductRequest;
import com.ecommerce.inventory.dto.ProductResponse;
import com.ecommerce.inventory.dto.StockCheckResponse;
import com.ecommerce.inventory.dto.StockReservationResponse;
import com.ecommerce.inventory.model.ReservationStatus;
import com.ecommerce.inventory.service.InventoryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * API REST d'inventory-service. La réservation du stock des commandes ne passe plus par
 * cette API : elle est déclenchée par les événements de order-service (RabbitMQ).
 */
@RestController
@RequestMapping("/api/inventory")
public class InventoryController {

    private final InventoryService inventoryService;

    public InventoryController(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    // ---------------- Gestion du stock ----------------

    @GetMapping("/products")
    public List<ProductResponse> getAllProducts() {
        return inventoryService.findAll();
    }

    @GetMapping("/products/{sku}")
    public ProductResponse getProduct(@PathVariable String sku) {
        return inventoryService.findBySku(sku);
    }

    @PostMapping("/products")
    @ResponseStatus(HttpStatus.CREATED)
    public ProductResponse addProduct(@Valid @RequestBody ProductRequest request) {
        return inventoryService.create(request);
    }

    @PutMapping("/products/{sku}")
    public ProductResponse updateProduct(@PathVariable String sku, @Valid @RequestBody ProductRequest request) {
        return inventoryService.update(sku, request);
    }

    @DeleteMapping("/products/{sku}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteProduct(@PathVariable String sku) {
        inventoryService.delete(sku);
    }

    /** Approvisionnement : ajoute du stock et sert les commandes en attente. */
    @PatchMapping("/products/{sku}/restock")
    public ProductResponse restock(@PathVariable String sku, @RequestParam @Min(1) int quantity) {
        inventoryService.restock(sku, quantity);
        return inventoryService.findBySku(sku);
    }

    // ---------------- Vérification du stock ----------------

    @GetMapping("/check")
    public StockCheckResponse checkStock(@RequestParam String sku,
                                         @RequestParam(defaultValue = "1") @Min(1) int quantity) {
        return inventoryService.checkStock(sku, quantity);
    }

    @PostMapping("/check")
    public List<StockCheckResponse> checkStock(@RequestBody @NotEmpty List<@Valid OrderItemDto> items) {
        return inventoryService.checkStock(items);
    }

    // ---------------- Commandes en attente d'approvisionnement ----------------

    @GetMapping("/backorders")
    public List<StockReservationResponse> getBackOrders() {
        return inventoryService.findBackOrders();
    }

    /** Déclenche manuellement la vérification (elle est aussi planifiée périodiquement). */
    @PostMapping("/backorders/process")
    public List<Long> processBackOrders() {
        return inventoryService.processBackOrders();
    }

    // ---------------- Consultation des réservations ----------------

    @GetMapping("/reservations")
    public List<StockReservationResponse> getReservations(@RequestParam(required = false) Long orderId,
                                                          @RequestParam(required = false) ReservationStatus status) {
        return inventoryService.findReservations(orderId, status);
    }
}
