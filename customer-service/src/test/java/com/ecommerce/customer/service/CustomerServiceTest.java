package com.ecommerce.customer.service;

import com.ecommerce.customer.dto.CustomerRequest;
import com.ecommerce.customer.dto.CustomerResponse;
import com.ecommerce.customer.exception.DuplicateResourceException;
import com.ecommerce.customer.exception.ResourceNotFoundException;
import com.ecommerce.customer.messaging.EventPublisher;
import com.ecommerce.customer.messaging.OutboxEvent;
import com.ecommerce.customer.messaging.OutboxEventRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Base H2 réelle, schéma créé par Flyway et validé par Hibernate. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({CustomerService.class, EventPublisher.class})
class CustomerServiceTest {

    @Autowired
    CustomerService customerService;

    @Autowired
    OutboxEventRepository outbox;

    private static CustomerRequest request(String email) {
        return new CustomerRequest("Jean", "Dupont", email, "+33 6 00 00 00 00",
                "1 place du Capitole", "Toulouse", "31000", "France");
    }

    @Test
    void demoCustomersAreLoadedByFlyway() {
        assertThat(customerService.findAll(null)).extracting(CustomerResponse::email)
                .contains("alice.martin@example.com", "bruno.durand@example.com");
    }

    @Test
    void registersCustomerWithNormalizedEmail() {
        CustomerResponse created = customerService.register(request("  Jean.Dupont@Example.com "));

        assertThat(created.id()).isNotNull();
        assertThat(created.email()).isEqualTo("jean.dupont@example.com");
        assertThat(customerService.findAll("JEAN.DUPONT@example.com")).hasSize(1);
    }

    @Test
    void refusesDuplicateEmail() {
        customerService.register(request("jean@example.com"));

        assertThatThrownBy(() -> customerService.register(request("JEAN@example.com")))
                .isInstanceOf(DuplicateResourceException.class);
    }

    @Test
    void updatesCustomer() {
        Long id = customerService.register(request("jean@example.com")).id();

        CustomerResponse updated = customerService.update(id, new CustomerRequest("Jean", "Martin",
                "jean.martin@example.com", null, null, "Paris", "75001", "France"));

        assertThat(updated.lastName()).isEqualTo("Martin");
        assertThat(updated.city()).isEqualTo("Paris");
        assertThat(updated.email()).isEqualTo("jean.martin@example.com");
    }

    @Test
    void deletePublishesCustomerDeletedThroughOutbox() {
        Long id = customerService.register(request("jean@example.com")).id();

        customerService.delete(id);

        assertThatThrownBy(() -> customerService.findById(id)).isInstanceOf(ResourceNotFoundException.class);
        List<OutboxEvent> events = outbox.findTop100ByPublishedAtIsNullOrderByIdAsc();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).getRoutingKey()).isEqualTo("customer.deleted");
        assertThat(events.get(0).getExchange()).isEqualTo("customer.events");
        assertThat(events.get(0).getPayload()).isEqualTo("{\"customerId\":" + id + "}");
    }
}
