package com.ecommerce.order.service;

import com.ecommerce.order.client.CustomerClient;
import com.ecommerce.order.client.InventoryClient;
import com.ecommerce.order.client.dto.CustomerResponse;
import com.ecommerce.order.config.OrderProperties;
import com.ecommerce.order.dto.OrderItemRequest;
import com.ecommerce.order.dto.OrderRequest;
import com.ecommerce.order.dto.OrderResponse;
import com.ecommerce.order.exception.InvalidOrderRequestException;
import com.ecommerce.order.exception.InvalidOrderStateException;
import com.ecommerce.order.exception.RemoteServiceException;
import com.ecommerce.order.messaging.EventPublisher;
import com.ecommerce.order.messaging.InboundEventHandler;
import com.ecommerce.order.messaging.OutboxEvent;
import com.ecommerce.order.messaging.OutboxEventRepository;
import com.ecommerce.order.messaging.event.InboundEvents.CustomerDeleted;
import com.ecommerce.order.messaging.event.InboundEvents.MissingItem;
import com.ecommerce.order.messaging.event.InboundEvents.PricedItem;
import com.ecommerce.order.messaging.event.InboundEvents.StockPending;
import com.ecommerce.order.messaging.event.InboundEvents.StockRejected;
import com.ecommerce.order.messaging.event.InboundEvents.StockReserved;
import com.ecommerce.order.model.OrderStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/** Base H2 réelle (Flyway + validation Hibernate) ; les appels REST sortants sont simulés. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({OrderService.class, EventPublisher.class, OrderProperties.class, InboundEventHandler.class})
class OrderServiceTest {

    @Autowired
    OrderService orderService;

    @Autowired
    InboundEventHandler inboundEventHandler;

    @Autowired
    OutboxEventRepository outbox;

    @MockBean
    CustomerClient customerClient;

    @MockBean
    InventoryClient inventoryClient;

    @BeforeEach
    void customersExist() {
        when(customerClient.getCustomer(anyLong()))
                .thenAnswer(inv -> new CustomerResponse(inv.getArgument(0), "Alice", "Martin", "alice@example.com"));
    }

    private OrderResponse createOrder(Long customerId, OrderItemRequest... items) {
        return orderService.create(new OrderRequest(customerId, List.of(items)));
    }

    private List<OutboxEvent> publishedEvents() {
        return outbox.findTop100ByPublishedAtIsNullOrderByIdAsc();
    }

    @Test
    void createStoresOrderAndPublishesOrderCreated() {
        OrderResponse order = createOrder(1L,
                new OrderItemRequest("LAPTOP-001", 1),
                new OrderItemRequest("MOUSE-001", 2),
                new OrderItemRequest("LAPTOP-001", 1)); // même SKU : regroupé

        assertThat(order.status()).isEqualTo(OrderStatus.CREATED);
        assertThat(order.revision()).isEqualTo(1);
        assertThat(order.items()).extracting(i -> i.sku() + "x" + i.quantity())
                .containsExactly("LAPTOP-001x2", "MOUSE-001x2");

        List<OutboxEvent> events = publishedEvents();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).getRoutingKey()).isEqualTo("order.created");
        assertThat(events.get(0).getPayload()).contains("\"orderId\":" + order.id(), "\"revision\":1",
                "{\"sku\":\"LAPTOP-001\",\"quantity\":2}");
    }

    @Test
    void createRefusesUnknownCustomer() {
        when(customerClient.getCustomer(99L)).thenThrow(new RemoteServiceException(404, "Client introuvable : 99"));

        assertThatThrownBy(() -> createOrder(99L, new OrderItemRequest("LAPTOP-001", 1)))
                .isInstanceOf(InvalidOrderRequestException.class)
                .hasMessageContaining("99");
        assertThat(publishedEvents()).isEmpty();
    }

    @Test
    void createRefusesQuantityAboveConfiguredLimit() {
        assertThatThrownBy(() -> createOrder(1L, new OrderItemRequest("MOUSE-001", 101)))
                .isInstanceOf(InvalidOrderRequestException.class)
                .hasMessageContaining("100");
    }

    @Test
    void stockReservedConfirmsOrderWithPrices() {
        OrderResponse order = createOrder(1L, new OrderItemRequest("LAPTOP-001", 2), new OrderItemRequest("MOUSE-001", 1));

        orderService.onStockReserved(new StockReserved(order.id(), 1, List.of(
                new PricedItem("LAPTOP-001", 2, new BigDecimal("899.99")),
                new PricedItem("MOUSE-001", 1, new BigDecimal("24.90")))));

        OrderResponse confirmed = orderService.findById(order.id());
        assertThat(confirmed.status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(confirmed.totalAmount()).isEqualByComparingTo("1824.88");
    }

    @Test
    void stockPendingThenReservedAfterRestock() {
        OrderResponse order = createOrder(2L, new OrderItemRequest("SCREEN-001", 3));
        List<PricedItem> priced = List.of(new PricedItem("SCREEN-001", 3, new BigDecimal("329.00")));

        orderService.onStockPending(new StockPending(order.id(), 1, priced, List.of(new MissingItem("SCREEN-001", 3, 0))));
        OrderResponse pending = orderService.findById(order.id());
        assertThat(pending.status()).isEqualTo(OrderStatus.PENDING_STOCK);
        assertThat(pending.statusReason()).contains("SCREEN-001");
        assertThat(pending.totalAmount()).isEqualByComparingTo("987.00");

        orderService.onStockReserved(new StockReserved(order.id(), 1, priced));
        assertThat(orderService.findById(order.id()).status()).isEqualTo(OrderStatus.CONFIRMED);
    }

    @Test
    void stockRejectedRejectsOrder() {
        OrderResponse order = createOrder(1L, new OrderItemRequest("XXX", 1));

        orderService.onStockRejected(new StockRejected(order.id(), 1, "Article(s) introuvable(s) : XXX"));

        OrderResponse rejected = orderService.findById(order.id());
        assertThat(rejected.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(rejected.statusReason()).contains("XXX");
    }

    @Test
    void responseForAnOutdatedRevisionIsIgnored() {
        OrderResponse order = createOrder(1L, new OrderItemRequest("LAPTOP-001", 1));
        orderService.update(order.id(), new OrderRequest(1L, List.of(new OrderItemRequest("LAPTOP-001", 3))));

        // Réponse tardive à la révision 1 : ne doit pas confirmer la révision 2
        orderService.onStockReserved(new StockReserved(order.id(), 1,
                List.of(new PricedItem("LAPTOP-001", 1, new BigDecimal("899.99")))));

        OrderResponse current = orderService.findById(order.id());
        assertThat(current.revision()).isEqualTo(2);
        assertThat(current.status()).isEqualTo(OrderStatus.CREATED);
        assertThat(publishedEvents()).extracting(OutboxEvent::getRoutingKey)
                .containsExactly("order.created", "order.updated");
    }

    @Test
    void cancelPublishesOrderCancelledAndLateReservationIsIgnored() {
        OrderResponse order = createOrder(1L, new OrderItemRequest("LAPTOP-001", 1));

        orderService.cancel(order.id());
        orderService.onStockReserved(new StockReserved(order.id(), 1,
                List.of(new PricedItem("LAPTOP-001", 1, new BigDecimal("899.99")))));

        assertThat(orderService.findById(order.id()).status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(publishedEvents()).extracting(OutboxEvent::getRoutingKey)
                .containsExactly("order.created", "order.cancelled");
        assertThatThrownBy(() -> orderService.cancel(order.id())).isInstanceOf(InvalidOrderStateException.class);
    }

    @Test
    void onlyConfirmedOrdersCanBeShipped() {
        OrderResponse order = createOrder(1L, new OrderItemRequest("LAPTOP-001", 1));
        assertThatThrownBy(() -> orderService.ship(order.id())).isInstanceOf(InvalidOrderStateException.class);

        orderService.onStockReserved(new StockReserved(order.id(), 1,
                List.of(new PricedItem("LAPTOP-001", 1, new BigDecimal("899.99")))));
        assertThat(orderService.ship(order.id()).status()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(publishedEvents()).extracting(OutboxEvent::getRoutingKey).contains("order.shipped");
    }

    @Test
    void customerDeletionCancelsActiveOrdersOnly() {
        OrderResponse active = createOrder(5L, new OrderItemRequest("LAPTOP-001", 1));
        OrderResponse shipped = createOrder(5L, new OrderItemRequest("MOUSE-001", 1));
        orderService.onStockReserved(new StockReserved(shipped.id(), 1,
                List.of(new PricedItem("MOUSE-001", 1, new BigDecimal("24.90")))));
        orderService.ship(shipped.id());

        orderService.onCustomerDeleted(new CustomerDeleted(5L));

        assertThat(orderService.findById(active.id()).status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(orderService.findById(shipped.id()).status()).isEqualTo(OrderStatus.SHIPPED);
    }

    @Test
    void duplicateMessageIsProcessedOnlyOnce() throws Exception {
        OrderResponse order = createOrder(1L, new OrderItemRequest("LAPTOP-001", 1));
        String pending = "{\"orderId\":" + order.id() + ",\"revision\":%d,"
                + "\"items\":[{\"sku\":\"LAPTOP-001\",\"quantity\":1,\"unitPrice\":899.99}],"
                + "\"missingItems\":[{\"sku\":\"LAPTOP-001\",\"requestedQuantity\":1,\"availableQuantity\":0}]}";

        inboundEventHandler.onMessage(message("evt-1", "stock.pending", pending.formatted(1)));
        assertThat(orderService.findById(order.id()).status()).isEqualTo(OrderStatus.PENDING_STOCK);

        // Entre les deux livraisons, la commande est modifiée (révision 2, statut CREATED) :
        // si le doublon était traité, il la repasserait à tort en PENDING_STOCK.
        orderService.update(order.id(), new OrderRequest(1L, List.of(new OrderItemRequest("MOUSE-001", 1))));
        inboundEventHandler.onMessage(message("evt-1", "stock.pending", pending.formatted(2)));

        OrderResponse current = orderService.findById(order.id());
        assertThat(current.status()).isEqualTo(OrderStatus.CREATED);
        assertThat(current.revision()).isEqualTo(2);
    }

    private static Message message(String id, String routingKey, String json) {
        MessageProperties props = new MessageProperties();
        props.setMessageId(id);
        props.setReceivedRoutingKey(routingKey);
        return new Message(json.getBytes(StandardCharsets.UTF_8), props);
    }
}
