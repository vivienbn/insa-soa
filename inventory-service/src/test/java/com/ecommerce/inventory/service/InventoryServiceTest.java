package com.ecommerce.inventory.service;

import com.ecommerce.inventory.dto.ProductRequest;
import com.ecommerce.inventory.exception.ConflictException;
import com.ecommerce.inventory.messaging.EventPublisher;
import com.ecommerce.inventory.messaging.OutboxEvent;
import com.ecommerce.inventory.messaging.OutboxEventRepository;
import com.ecommerce.inventory.messaging.event.OrderEvents.Item;
import com.ecommerce.inventory.messaging.event.OrderEvents.OrderCancelled;
import com.ecommerce.inventory.messaging.event.OrderEvents.OrderPlaced;
import com.ecommerce.inventory.messaging.event.OrderEvents.OrderShipped;
import com.ecommerce.inventory.model.ReservationStatus;
import com.ecommerce.inventory.dto.StockReservationResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Base H2 réelle (Flyway + validation Hibernate), avec le jeu de démo :
 * LAPTOP-001 (10), PHONE-001 (25), MOUSE-001 (100), SCREEN-001 (0).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({InventoryService.class, EventPublisher.class})
class InventoryServiceTest {

    @Autowired
    InventoryService inventoryService;

    @Autowired
    OutboxEventRepository outbox;

    private static OrderPlaced placed(long orderId, int revision, Item... items) {
        return new OrderPlaced(orderId, revision, 1L, List.of(items));
    }

    private int stock(String sku) {
        return inventoryService.findBySku(sku).quantity();
    }

    private List<OutboxEvent> events() {
        return outbox.findTop100ByPublishedAtIsNullOrderByIdAsc();
    }

    private List<ReservationStatus> statuses(long orderId) {
        return inventoryService.findReservations(orderId, null).stream()
                .map(StockReservationResponse::status).toList();
    }

    @Test
    void reservesAllLinesWhenStockIsSufficient() {
        inventoryService.onOrderPlaced(placed(1, 1, new Item("LAPTOP-001", 2), new Item("MOUSE-001", 1)));

        assertThat(stock("LAPTOP-001")).isEqualTo(8);
        assertThat(stock("MOUSE-001")).isEqualTo(99);
        assertThat(statuses(1)).containsOnly(ReservationStatus.RESERVED);
        assertThat(events()).singleElement().satisfies(e -> {
            assertThat(e.getRoutingKey()).isEqualTo("stock.reserved");
            assertThat(e.getPayload()).contains("\"unitPrice\":899.99", "\"revision\":1");
        });
    }

    @Test
    void allOrNothing_putsWholeOrderOnHoldWhenOneLineIsMissing() {
        inventoryService.onOrderPlaced(placed(2, 1, new Item("LAPTOP-001", 1), new Item("SCREEN-001", 3)));

        assertThat(stock("LAPTOP-001")).isEqualTo(10); // rien n'est décrémenté
        assertThat(inventoryService.findBackOrders()).hasSize(2);
        assertThat(events()).singleElement().satisfies(e -> {
            assertThat(e.getRoutingKey()).isEqualTo("stock.pending");
            assertThat(e.getPayload()).contains("\"missingItems\":[{\"sku\":\"SCREEN-001\",\"requestedQuantity\":3,\"availableQuantity\":0}]");
        });
    }

    @Test
    void rejectsOrderWithUnknownSku() {
        inventoryService.onOrderPlaced(placed(3, 1, new Item("XXX", 1), new Item("LAPTOP-001", 1)));

        assertThat(stock("LAPTOP-001")).isEqualTo(10);
        assertThat(statuses(3)).isEmpty();
        assertThat(events()).singleElement().satisfies(e -> {
            assertThat(e.getRoutingKey()).isEqualTo("stock.rejected");
            assertThat(e.getPayload()).contains("XXX");
        });
    }

    @Test
    void restockFulfilsPendingOrdersInFifoOrder() {
        inventoryService.onOrderPlaced(placed(10, 1, new Item("SCREEN-001", 3)));
        inventoryService.onOrderPlaced(placed(11, 1, new Item("SCREEN-001", 2)));

        List<Long> fulfilled = inventoryService.restock("SCREEN-001", 4);

        assertThat(fulfilled).containsExactly(10L); // 11 attend toujours (4 - 3 = 1 < 2)
        assertThat(stock("SCREEN-001")).isEqualTo(1);
        assertThat(statuses(10)).containsOnly(ReservationStatus.RESERVED);
        assertThat(statuses(11)).containsOnly(ReservationStatus.PENDING);
        assertThat(events()).extracting(OutboxEvent::getRoutingKey)
                .containsExactly("stock.pending", "stock.pending", "stock.reserved");
    }

    @Test
    void increasingQuantityThroughUpdateAlsoFulfilsPendingOrders() {
        inventoryService.onOrderPlaced(placed(12, 1, new Item("SCREEN-001", 2)));

        inventoryService.update("SCREEN-001", new ProductRequest("SCREEN-001", "Écran 27\"", "QHD 144 Hz",
                new BigDecimal("329.00"), 5));

        assertThat(statuses(12)).containsOnly(ReservationStatus.RESERVED);
        assertThat(stock("SCREEN-001")).isEqualTo(3);
    }

    @Test
    void cancellationReleasesStockAndServesWaitingOrders() {
        inventoryService.onOrderPlaced(placed(20, 1, new Item("LAPTOP-001", 10)));
        inventoryService.onOrderPlaced(placed(21, 1, new Item("LAPTOP-001", 4)));
        assertThat(stock("LAPTOP-001")).isZero();

        inventoryService.onOrderCancelled(new OrderCancelled(20L));

        assertThat(statuses(20)).containsOnly(ReservationStatus.RELEASED);
        assertThat(statuses(21)).containsOnly(ReservationStatus.RESERVED);
        assertThat(stock("LAPTOP-001")).isEqualTo(6);
    }

    @Test
    void cancellingAPendingOrderAbandonsTheWait() {
        inventoryService.onOrderPlaced(placed(22, 1, new Item("SCREEN-001", 1)));

        inventoryService.onOrderCancelled(new OrderCancelled(22L));

        assertThat(statuses(22)).containsOnly(ReservationStatus.CANCELLED);
        assertThat(inventoryService.findBackOrders()).isEmpty();
    }

    @Test
    void orderUpdateReleasesPreviousReservationBeforeReservingAgain() {
        inventoryService.onOrderPlaced(placed(30, 1, new Item("LAPTOP-001", 8)));
        assertThat(stock("LAPTOP-001")).isEqualTo(2);

        // Révision 2 : 9 portables. Possible uniquement si les 8 de la révision 1 sont d'abord rendus.
        inventoryService.onOrderPlaced(placed(30, 2, new Item("LAPTOP-001", 9)));

        assertThat(stock("LAPTOP-001")).isEqualTo(1);
        assertThat(statuses(30)).containsExactly(ReservationStatus.RELEASED, ReservationStatus.RESERVED);
        assertThat(events().get(1).getPayload()).contains("\"revision\":2");
    }

    @Test
    void shippedReservationsAreConsumed() {
        inventoryService.onOrderPlaced(placed(40, 1, new Item("PHONE-001", 1)));

        inventoryService.onOrderShipped(new OrderShipped(40L));
        inventoryService.onOrderCancelled(new OrderCancelled(40L)); // sans effet après expédition

        assertThat(statuses(40)).containsOnly(ReservationStatus.SHIPPED);
        assertThat(stock("PHONE-001")).isEqualTo(24);
    }

    @Test
    void productInUseCannotBeDeletedOrRenamed() {
        inventoryService.onOrderPlaced(placed(50, 1, new Item("SCREEN-001", 1)));

        assertThatThrownBy(() -> inventoryService.delete("SCREEN-001")).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> inventoryService.update("SCREEN-001", new ProductRequest("SCREEN-002",
                "Écran", null, BigDecimal.TEN, 0))).isInstanceOf(ConflictException.class);

        inventoryService.delete("PHONE-001"); // aucun usage : suppression autorisée
    }
}
