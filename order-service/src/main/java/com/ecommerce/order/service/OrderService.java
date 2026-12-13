package com.ecommerce.order.service;

import com.ecommerce.order.client.CustomerClient;
import com.ecommerce.order.client.InventoryClient;
import com.ecommerce.order.client.dto.StockCheckResponse;
import com.ecommerce.order.config.OrderProperties;
import com.ecommerce.order.dto.OrderItemRequest;
import com.ecommerce.order.dto.OrderRequest;
import com.ecommerce.order.dto.OrderResponse;
import com.ecommerce.order.exception.InvalidOrderRequestException;
import com.ecommerce.order.exception.InvalidOrderStateException;
import com.ecommerce.order.exception.RemoteServiceException;
import com.ecommerce.order.exception.ResourceNotFoundException;
import com.ecommerce.order.messaging.EventPublisher;
import com.ecommerce.order.messaging.RabbitConfig;
import com.ecommerce.order.messaging.event.InboundEvents.CustomerDeleted;
import com.ecommerce.order.messaging.event.InboundEvents.PricedItem;
import com.ecommerce.order.messaging.event.InboundEvents.StockPending;
import com.ecommerce.order.messaging.event.InboundEvents.StockRejected;
import com.ecommerce.order.messaging.event.InboundEvents.StockReserved;
import com.ecommerce.order.messaging.event.OrderEvents;
import com.ecommerce.order.model.Order;
import com.ecommerce.order.model.OrderStatus;
import com.ecommerce.order.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Gestion des commandes. La réservation du stock suit une saga chorégraphiée :
 * order-service enregistre la commande et publie un événement (via l'outbox, dans la même
 * transaction) ; inventory-service répond de façon asynchrone par stock.reserved,
 * stock.pending ou stock.rejected. Aucune transaction distribuée, aucun appel bloquant.
 */
@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orderRepository;
    private final InventoryClient inventoryClient;
    private final CustomerClient customerClient;
    private final EventPublisher eventPublisher;
    private final OrderProperties properties;

    public OrderService(OrderRepository orderRepository, InventoryClient inventoryClient,
                        CustomerClient customerClient, EventPublisher eventPublisher,
                        OrderProperties properties) {
        this.orderRepository = orderRepository;
        this.inventoryClient = inventoryClient;
        this.customerClient = customerClient;
        this.eventPublisher = eventPublisher;
        this.properties = properties;
    }

    // ------------------------------------------------------------------
    // Consultation
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<OrderResponse> findAll(Long customerId, OrderStatus status) {
        List<Order> orders;
        if (customerId != null && status != null) {
            orders = orderRepository.findByCustomerIdAndStatus(customerId, status);
        } else if (customerId != null) {
            orders = orderRepository.findByCustomerId(customerId);
        } else if (status != null) {
            orders = orderRepository.findByStatus(status);
        } else {
            orders = orderRepository.findAll();
        }
        return orders.stream().map(OrderResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public OrderResponse findById(Long id) {
        return OrderResponse.from(getOrder(id));
    }

    // ------------------------------------------------------------------
    // Création / mise à jour / annulation / suppression
    // ------------------------------------------------------------------

    /**
     * Enregistre la commande (statut CREATED) et publie order.created. Le client est vérifié
     * de façon synchrone auprès de customer-service : on ne crée pas de commande pour un client inconnu.
     */
    @Transactional
    public OrderResponse create(OrderRequest request) {
        Map<String, Integer> items = mergeAndValidate(request.items());
        ensureCustomerExists(request.customerId());

        Order order = new Order(request.customerId());
        order.replaceItems(items);
        order = orderRepository.save(order);

        publishPlaced(order, RabbitConfig.ORDER_CREATED);
        log.info("Commande {} créée, en attente de réservation du stock", order.getId());
        return OrderResponse.from(order);
    }

    /**
     * Remplace les lignes (et éventuellement le client) d'une commande non expédiée.
     * Une nouvelle révision est publiée (order.updated) : inventory-service libère
     * l'ancienne réservation puis réserve à nouveau.
     */
    @Transactional
    public OrderResponse update(Long id, OrderRequest request) {
        Order order = getOrder(id);
        ensureModifiable(order);
        Map<String, Integer> items = mergeAndValidate(request.items());
        if (!Objects.equals(order.getCustomerId(), request.customerId())) {
            ensureCustomerExists(request.customerId());
            order.setCustomerId(request.customerId());
        }
        order.replaceItems(items);
        order.startNewRevision();
        publishPlaced(order, RabbitConfig.ORDER_UPDATED);
        log.info("Commande {} modifiée (révision {})", id, order.getRevision());
        return OrderResponse.from(order);
    }

    @Transactional
    public OrderResponse cancel(Long id) {
        Order order = getOrder(id);
        ensureModifiable(order);
        cancelAndRelease(order, "Annulée à la demande du client");
        return OrderResponse.from(order);
    }

    /** Supprime la commande ; si elle était encore active, son stock est d'abord libéré. */
    @Transactional
    public void delete(Long id) {
        Order order = getOrder(id);
        if (order.isModifiable()) {
            eventPublisher.publish(RabbitConfig.ORDER_EXCHANGE, RabbitConfig.ORDER_CANCELLED, id,
                    new OrderEvents.OrderCancelled(id));
        }
        orderRepository.delete(order);
    }

    @Transactional
    public OrderResponse ship(Long id) {
        Order order = getOrder(id);
        if (order.getStatus() != OrderStatus.CONFIRMED) {
            throw new InvalidOrderStateException("Seule une commande confirmée peut être expédiée (statut actuel : "
                    + order.getStatus() + ")");
        }
        order.setStatus(OrderStatus.SHIPPED);
        eventPublisher.publish(RabbitConfig.ORDER_EXCHANGE, RabbitConfig.ORDER_SHIPPED, id,
                new OrderEvents.OrderShipped(id));
        return OrderResponse.from(order);
    }

    // ------------------------------------------------------------------
    // Vérification du stock (requête synchrone vers inventory-service)
    // ------------------------------------------------------------------

    public StockCheckResponse checkStock(String sku, int quantity) {
        return inventoryClient.checkStock(sku, quantity);
    }

    // ------------------------------------------------------------------
    // Réactions aux événements (saga)
    // ------------------------------------------------------------------

    /** stock.reserved : à la création, ou plus tard quand une commande en attente est approvisionnée. */
    @Transactional
    public void onStockReserved(StockReserved event) {
        findCurrent(event.orderId(), event.revision(), OrderStatus.CREATED, OrderStatus.PENDING_STOCK)
                .ifPresent(order -> {
                    order.applyPrices(prices(event.items()));
                    order.setStatus(OrderStatus.CONFIRMED);
                    order.setStatusReason(null);
                    log.info("Commande {} confirmée : stock réservé", order.getId());
                });
    }

    @Transactional
    public void onStockPending(StockPending event) {
        findCurrent(event.orderId(), event.revision(), OrderStatus.CREATED)
                .ifPresent(order -> {
                    order.applyPrices(prices(event.items()));
                    order.setStatus(OrderStatus.PENDING_STOCK);
                    order.setStatusReason("En attente d'approvisionnement : " + event.missingItems().stream()
                            .map(m -> m.sku() + " (demandé " + m.requestedQuantity()
                                    + ", disponible " + m.availableQuantity() + ")")
                            .collect(Collectors.joining(", ")));
                    log.info("Commande {} en attente d'approvisionnement", order.getId());
                });
    }

    @Transactional
    public void onStockRejected(StockRejected event) {
        findCurrent(event.orderId(), event.revision(), OrderStatus.CREATED)
                .ifPresent(order -> {
                    order.setStatus(OrderStatus.REJECTED);
                    order.setStatusReason(event.reason());
                    log.info("Commande {} refusée : {}", order.getId(), event.reason());
                });
    }

    /** customer.deleted : les commandes non expédiées du client sont annulées (et leur stock libéré). */
    @Transactional
    public void onCustomerDeleted(CustomerDeleted event) {
        List<Order> active = orderRepository.findByCustomerIdAndStatusIn(event.customerId(),
                EnumSet.of(OrderStatus.CREATED, OrderStatus.PENDING_STOCK, OrderStatus.CONFIRMED));
        active.forEach(order -> cancelAndRelease(order, "Client supprimé"));
        log.info("Client {} supprimé : {} commande(s) annulée(s)", event.customerId(), active.size());
    }

    // ------------------------------------------------------------------
    // Méthodes utilitaires
    // ------------------------------------------------------------------

    private void cancelAndRelease(Order order, String reason) {
        order.setStatus(OrderStatus.CANCELLED);
        order.setStatusReason(reason);
        eventPublisher.publish(RabbitConfig.ORDER_EXCHANGE, RabbitConfig.ORDER_CANCELLED, order.getId(),
                new OrderEvents.OrderCancelled(order.getId()));
    }

    private void publishPlaced(Order order, String routingKey) {
        List<OrderEvents.Item> items = order.getItems().stream()
                .map(i -> new OrderEvents.Item(i.getSku(), i.getQuantity()))
                .toList();
        eventPublisher.publish(RabbitConfig.ORDER_EXCHANGE, routingKey, order.getId(),
                new OrderEvents.OrderPlaced(order.getId(), order.getRevision(), order.getCustomerId(), items));
    }

    /**
     * Renvoie la commande si la réponse concerne bien sa révision courante et qu'elle est dans
     * un statut attendu. Sinon la réponse est périmée (commande modifiée, annulée ou supprimée
     * entre-temps) et on l'ignore : inventory-service traitera l'événement suivant de la commande.
     */
    private Optional<Order> findCurrent(Long orderId, Integer revision, OrderStatus... expected) {
        Optional<Order> found = orderRepository.findById(orderId);
        if (found.isEmpty()) {
            log.info("Réponse d'inventaire pour la commande {} supprimée : ignorée", orderId);
            return Optional.empty();
        }
        Order order = found.get();
        if (!Objects.equals(order.getRevision(), revision) || !EnumSet.of(expected[0], expected).contains(order.getStatus())) {
            log.info("Réponse d'inventaire périmée pour la commande {} (révision {} / courante {}, statut {}) : ignorée",
                    orderId, revision, order.getRevision(), order.getStatus());
            return Optional.empty();
        }
        return found;
    }

    private static Map<String, BigDecimal> prices(List<PricedItem> items) {
        return items.stream().collect(Collectors.toMap(PricedItem::sku, PricedItem::unitPrice, (a, b) -> a));
    }

    /** Regroupe les lignes d'un même SKU et applique la limite de quantité (configurable à chaud). */
    private Map<String, Integer> mergeAndValidate(List<OrderItemRequest> requested) {
        Map<String, Integer> merged = new LinkedHashMap<>();
        requested.forEach(i -> merged.merge(i.sku().trim(), i.quantity(), Integer::sum));
        int max = properties.getMaxQuantityPerItem();
        merged.forEach((sku, qty) -> {
            if (qty > max) {
                throw new InvalidOrderRequestException("Quantité demandée pour " + sku + " (" + qty
                        + ") supérieure au maximum autorisé (" + max + ")");
            }
        });
        return merged;
    }

    private void ensureCustomerExists(Long customerId) {
        try {
            customerClient.getCustomer(customerId);
        } catch (RemoteServiceException e) {
            if (e.getStatus() == 404) {
                throw new InvalidOrderRequestException("Client introuvable : " + customerId);
            }
            throw e;
        }
    }

    private void ensureModifiable(Order order) {
        if (!order.isModifiable()) {
            throw new InvalidOrderStateException("La commande " + order.getId() + " au statut "
                    + order.getStatus() + " ne peut plus être modifiée");
        }
    }

    private Order getOrder(Long id) {
        return orderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Commande introuvable : " + id));
    }
}
