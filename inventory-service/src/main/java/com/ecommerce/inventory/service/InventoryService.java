package com.ecommerce.inventory.service;

import com.ecommerce.inventory.dto.OrderItemDto;
import com.ecommerce.inventory.dto.ProductRequest;
import com.ecommerce.inventory.dto.ProductResponse;
import com.ecommerce.inventory.dto.StockCheckResponse;
import com.ecommerce.inventory.dto.StockReservationResponse;
import com.ecommerce.inventory.exception.ConflictException;
import com.ecommerce.inventory.exception.DuplicateResourceException;
import com.ecommerce.inventory.exception.ResourceNotFoundException;
import com.ecommerce.inventory.messaging.EventPublisher;
import com.ecommerce.inventory.messaging.RabbitConfig;
import com.ecommerce.inventory.messaging.event.InventoryEvents.MissingItem;
import com.ecommerce.inventory.messaging.event.InventoryEvents.PricedItem;
import com.ecommerce.inventory.messaging.event.InventoryEvents.StockPending;
import com.ecommerce.inventory.messaging.event.InventoryEvents.StockRejected;
import com.ecommerce.inventory.messaging.event.InventoryEvents.StockReserved;
import com.ecommerce.inventory.messaging.event.OrderEvents.OrderCancelled;
import com.ecommerce.inventory.messaging.event.OrderEvents.OrderPlaced;
import com.ecommerce.inventory.messaging.event.OrderEvents.OrderShipped;
import com.ecommerce.inventory.model.Product;
import com.ecommerce.inventory.model.ReservationStatus;
import com.ecommerce.inventory.model.StockReservation;
import com.ecommerce.inventory.repository.ProductRepository;
import com.ecommerce.inventory.repository.StockReservationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class InventoryService {

    private static final Logger log = LoggerFactory.getLogger(InventoryService.class);

    /** Réservations qui bloquent du stock ou une attente : un article concerné ne peut être ni supprimé ni renommé. */
    private static final Set<ReservationStatus> ACTIVE = EnumSet.of(ReservationStatus.PENDING, ReservationStatus.RESERVED);

    private final ProductRepository productRepository;
    private final StockReservationRepository reservationRepository;
    private final EventPublisher eventPublisher;

    public InventoryService(ProductRepository productRepository, StockReservationRepository reservationRepository,
                            EventPublisher eventPublisher) {
        this.productRepository = productRepository;
        this.reservationRepository = reservationRepository;
        this.eventPublisher = eventPublisher;
    }

    // ------------------------------------------------------------------
    // Gestion du stock (articles)
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<ProductResponse> findAll() {
        return productRepository.findAll().stream().map(ProductResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public ProductResponse findBySku(String sku) {
        return ProductResponse.from(getProduct(sku));
    }

    @Transactional
    public ProductResponse create(ProductRequest request) {
        if (productRepository.existsBySku(request.sku())) {
            throw new DuplicateResourceException("Un article avec le SKU " + request.sku() + " existe déjà");
        }
        Product product = new Product(request.sku(), request.name(), request.description(),
                request.price(), request.quantity());
        return ProductResponse.from(productRepository.save(product));
    }

    /**
     * Met à jour un article. Si la quantité augmente, les commandes en attente sont
     * aussitôt réexaminées (comme pour un approvisionnement).
     */
    @Transactional
    public ProductResponse update(String sku, ProductRequest request) {
        Product product = getProduct(sku);
        if (!sku.equals(request.sku())) {
            if (productRepository.existsBySku(request.sku())) {
                throw new DuplicateResourceException("Un article avec le SKU " + request.sku() + " existe déjà");
            }
            if (reservationRepository.existsBySkuAndStatusIn(sku, ACTIVE)) {
                throw new ConflictException("Le SKU " + sku + " est utilisé par des commandes en cours : il ne peut pas être modifié");
            }
        }
        boolean stockIncreased = request.quantity() > product.getQuantity();
        product.setSku(request.sku());
        product.setName(request.name());
        product.setDescription(request.description());
        product.setPrice(request.price());
        product.setQuantity(request.quantity());
        if (stockIncreased) {
            processBackOrders();
        }
        return ProductResponse.from(product);
    }

    /** Un article réservé ou attendu par des commandes en cours ne peut pas être supprimé. */
    @Transactional
    public void delete(String sku) {
        Product product = getProduct(sku);
        if (reservationRepository.existsBySkuAndStatusIn(sku, ACTIVE)) {
            throw new ConflictException("L'article " + sku
                    + " est réservé ou attendu par des commandes en cours : suppression impossible");
        }
        productRepository.delete(product);
    }

    /**
     * Approvisionnement : ajoute du stock puis sert immédiatement les commandes en attente.
     *
     * @return les identifiants des commandes qui ont pu être servies
     */
    @Transactional
    public List<Long> restock(String sku, int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("La quantité à ajouter doit être positive");
        }
        getProduct(sku).increaseStock(quantity);
        return processBackOrders();
    }

    // ------------------------------------------------------------------
    // Vérification du stock
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public StockCheckResponse checkStock(String sku, int quantity) {
        return toStockCheck(getProduct(sku), quantity);
    }

    @Transactional(readOnly = true)
    public List<StockCheckResponse> checkStock(List<OrderItemDto> items) {
        Map<String, Integer> merged = new LinkedHashMap<>();
        items.forEach(i -> merged.merge(i.sku(), i.quantity(), Integer::sum));
        Map<String, Product> products = productsBySku(merged.keySet());
        List<String> unknown = merged.keySet().stream().filter(s -> !products.containsKey(s)).toList();
        if (!unknown.isEmpty()) {
            throw new ResourceNotFoundException("Article(s) introuvable(s) : " + String.join(", ", unknown));
        }
        return merged.entrySet().stream()
                .map(e -> toStockCheck(products.get(e.getKey()), e.getValue()))
                .toList();
    }

    // ------------------------------------------------------------------
    // Saga : réactions aux événements de commande
    // ------------------------------------------------------------------

    /**
     * order.created / order.updated : libère ce qui était réservé pour la commande (cas d'une
     * modification) puis réserve le stock en « tout ou rien ». Répond par stock.reserved,
     * stock.pending (en attente d'approvisionnement) ou stock.rejected (article inconnu).
     */
    @Transactional
    public void onOrderPlaced(OrderPlaced event) {
        boolean stockFreed = releaseActiveReservations(event.orderId());

        Map<String, Integer> items = new LinkedHashMap<>();
        event.items().forEach(i -> items.merge(i.sku(), i.quantity(), Integer::sum));
        Map<String, Product> products = productsBySku(items.keySet());

        List<String> unknown = items.keySet().stream().filter(s -> !products.containsKey(s)).toList();
        if (!unknown.isEmpty()) {
            String reason = "Article(s) introuvable(s) : " + String.join(", ", unknown);
            publish(RabbitConfig.STOCK_REJECTED, event.orderId(),
                    new StockRejected(event.orderId(), event.revision(), reason));
            log.info("Commande {} refusée : {}", event.orderId(), reason);
        } else {
            List<PricedItem> priced = items.entrySet().stream()
                    .map(e -> new PricedItem(e.getKey(), e.getValue(), products.get(e.getKey()).getPrice()))
                    .toList();
            List<MissingItem> missing = items.entrySet().stream()
                    .filter(e -> !products.get(e.getKey()).hasStock(e.getValue()))
                    .map(e -> new MissingItem(e.getKey(), e.getValue(), products.get(e.getKey()).getQuantity()))
                    .toList();

            if (missing.isEmpty()) {
                items.forEach((sku, qty) -> {
                    products.get(sku).decreaseStock(qty);
                    reservationRepository.save(new StockReservation(event.orderId(), event.revision(), sku, qty,
                            ReservationStatus.RESERVED));
                });
                publish(RabbitConfig.STOCK_RESERVED, event.orderId(),
                        new StockReserved(event.orderId(), event.revision(), priced));
                log.info("Stock réservé pour la commande {}", event.orderId());
            } else {
                items.forEach((sku, qty) -> reservationRepository.save(
                        new StockReservation(event.orderId(), event.revision(), sku, qty, ReservationStatus.PENDING)));
                publish(RabbitConfig.STOCK_PENDING, event.orderId(),
                        new StockPending(event.orderId(), event.revision(), priced, missing));
                log.info("Commande {} en attente d'approvisionnement ({} article(s) manquant(s))",
                        event.orderId(), missing.size());
            }
        }

        if (stockFreed) {
            processBackOrders(); // le stock libéré par la modification peut servir d'autres commandes
        }
    }

    /** order.cancelled : rend le stock réservé (ou abandonne l'attente) puis sert les commandes en attente. */
    @Transactional
    public void onOrderCancelled(OrderCancelled event) {
        if (releaseActiveReservations(event.orderId())) {
            processBackOrders();
        }
        log.info("Réservations de la commande {} libérées", event.orderId());
    }

    /** order.shipped : le stock réservé est définitivement consommé. */
    @Transactional
    public void onOrderShipped(OrderShipped event) {
        reservationRepository.findByOrderIdAndStatusIn(event.orderId(), EnumSet.of(ReservationStatus.RESERVED))
                .forEach(r -> r.changeStatus(ReservationStatus.SHIPPED));
    }

    // ------------------------------------------------------------------
    // Commandes en attente d'approvisionnement
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<StockReservationResponse> findBackOrders() {
        return reservationRepository.findByStatusOrderByCreatedAtAscIdAsc(ReservationStatus.PENDING).stream()
                .map(StockReservationResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public List<StockReservationResponse> findReservations(Long orderId, ReservationStatus status) {
        List<StockReservation> list;
        if (orderId != null) {
            list = reservationRepository.findByOrderIdOrderByIdAsc(orderId).stream()
                    .filter(r -> status == null || r.getStatus() == status)
                    .toList();
        } else if (status != null) {
            list = reservationRepository.findByStatusOrderByCreatedAtAscIdAsc(status);
        } else {
            list = reservationRepository.findAll();
        }
        return list.stream().map(StockReservationResponse::from).toList();
    }

    /**
     * Parcourt les commandes en attente (FIFO) et réserve le stock de celles qui peuvent
     * désormais être servies intégralement ; publie stock.reserved pour chacune.
     *
     * @return les identifiants des commandes servies
     */
    @Transactional
    public List<Long> processBackOrders() {
        List<StockReservation> pending = reservationRepository.findByStatusOrderByCreatedAtAscIdAsc(ReservationStatus.PENDING);
        if (pending.isEmpty()) {
            return List.of();
        }

        Map<Long, List<StockReservation>> byOrder = pending.stream()
                .collect(Collectors.groupingBy(StockReservation::getOrderId, LinkedHashMap::new, Collectors.toList()));
        Map<String, Product> products = productsBySku(
                pending.stream().map(StockReservation::getSku).collect(Collectors.toSet()));

        List<Long> fulfilled = new ArrayList<>();
        byOrder.forEach((orderId, lines) -> {
            boolean canFulfill = lines.stream().allMatch(line -> {
                Product p = products.get(line.getSku());
                return p != null && p.hasStock(line.getQuantity());
            });
            if (!canFulfill) {
                return;
            }
            List<PricedItem> priced = new ArrayList<>();
            lines.forEach(line -> {
                Product p = products.get(line.getSku());
                p.decreaseStock(line.getQuantity());
                line.changeStatus(ReservationStatus.RESERVED);
                priced.add(new PricedItem(line.getSku(), line.getQuantity(), p.getPrice()));
            });
            Integer revision = lines.get(0).getOrderRevision();
            publish(RabbitConfig.STOCK_RESERVED, orderId, new StockReserved(orderId, revision, priced));
            fulfilled.add(orderId);
        });

        if (!fulfilled.isEmpty()) {
            log.info("Commandes approvisionnées : {}", fulfilled);
        }
        return fulfilled;
    }

    // ------------------------------------------------------------------
    // Méthodes utilitaires
    // ------------------------------------------------------------------

    /**
     * Rend au stock les lignes RESERVED de la commande et abandonne ses lignes PENDING.
     *
     * @return true si du stock a été rendu
     */
    private boolean releaseActiveReservations(Long orderId) {
        List<StockReservation> active = reservationRepository.findByOrderIdAndStatusIn(orderId, ACTIVE);
        if (active.isEmpty()) {
            return false;
        }
        Map<String, Product> products = productsBySku(
                active.stream().map(StockReservation::getSku).collect(Collectors.toSet()));
        boolean freed = false;
        for (StockReservation r : active) {
            if (r.getStatus() == ReservationStatus.PENDING) {
                r.changeStatus(ReservationStatus.CANCELLED);
                continue;
            }
            Product product = products.get(r.getSku());
            if (product != null) {
                product.increaseStock(r.getQuantity());
                freed = true;
            } else {
                log.warn("Article {} introuvable : stock non restitué pour la commande {}", r.getSku(), orderId);
            }
            r.changeStatus(ReservationStatus.RELEASED);
        }
        return freed;
    }

    private void publish(String routingKey, Long orderId, Object event) {
        eventPublisher.publish(RabbitConfig.INVENTORY_EXCHANGE, routingKey, orderId, event);
    }

    private Product getProduct(String sku) {
        return productRepository.findBySku(sku)
                .orElseThrow(() -> new ResourceNotFoundException("Article introuvable : " + sku));
    }

    private Map<String, Product> productsBySku(Collection<String> skus) {
        return productRepository.findBySkuIn(skus).stream()
                .collect(Collectors.toMap(Product::getSku, Function.identity()));
    }

    private StockCheckResponse toStockCheck(Product product, int requested) {
        return new StockCheckResponse(product.getSku(), requested, product.getQuantity(),
                product.hasStock(requested));
    }
}
