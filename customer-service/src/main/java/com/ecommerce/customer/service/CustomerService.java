package com.ecommerce.customer.service;

import com.ecommerce.customer.dto.CustomerRequest;
import com.ecommerce.customer.dto.CustomerResponse;
import com.ecommerce.customer.exception.DuplicateResourceException;
import com.ecommerce.customer.exception.ResourceNotFoundException;
import com.ecommerce.customer.messaging.EventPublisher;
import com.ecommerce.customer.messaging.RabbitConfig;
import com.ecommerce.customer.messaging.event.CustomerDeletedEvent;
import com.ecommerce.customer.model.Customer;
import com.ecommerce.customer.repository.CustomerRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class CustomerService {

    private static final Logger log = LoggerFactory.getLogger(CustomerService.class);

    private final CustomerRepository customerRepository;
    private final EventPublisher eventPublisher;

    public CustomerService(CustomerRepository customerRepository, EventPublisher eventPublisher) {
        this.customerRepository = customerRepository;
        this.eventPublisher = eventPublisher;
    }

    @Transactional(readOnly = true)
    public List<CustomerResponse> findAll(String email) {
        if (email != null && !email.isBlank()) {
            return customerRepository.findByEmailIgnoreCase(email.trim()).stream()
                    .map(CustomerResponse::from).toList();
        }
        return customerRepository.findAll().stream().map(CustomerResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public CustomerResponse findById(Long id) {
        return CustomerResponse.from(getCustomer(id));
    }

    /** Enregistrement d'un nouveau client. L'email est unique. */
    @Transactional
    public CustomerResponse register(CustomerRequest request) {
        String email = normalizeEmail(request.email());
        if (customerRepository.existsByEmailIgnoreCase(email)) {
            throw new DuplicateResourceException("Un client avec l'email " + email + " existe déjà");
        }
        Customer customer = new Customer(request.firstName(), request.lastName(), email);
        apply(customer, request);
        customer = customerRepository.save(customer);
        log.info("Client {} enregistré", customer.getId());
        return CustomerResponse.from(customer);
    }

    @Transactional
    public CustomerResponse update(Long id, CustomerRequest request) {
        Customer customer = getCustomer(id);
        String email = normalizeEmail(request.email());
        if (!email.equalsIgnoreCase(customer.getEmail()) && customerRepository.existsByEmailIgnoreCase(email)) {
            throw new DuplicateResourceException("Un client avec l'email " + email + " existe déjà");
        }
        customer.setEmail(email);
        apply(customer, request);
        return CustomerResponse.from(customer);
    }

    /**
     * Supprime le client et publie CustomerDeleted (dans la même transaction, via l'outbox) :
     * order-service annulera ses commandes non expédiées, ce qui libérera le stock réservé.
     */
    @Transactional
    public void delete(Long id) {
        Customer customer = getCustomer(id);
        customerRepository.delete(customer);
        eventPublisher.publish(RabbitConfig.CUSTOMER_EXCHANGE, RabbitConfig.CUSTOMER_DELETED, id,
                new CustomerDeletedEvent(id));
        log.info("Client {} supprimé", id);
    }

    private void apply(Customer customer, CustomerRequest request) {
        customer.setFirstName(request.firstName().trim());
        customer.setLastName(request.lastName().trim());
        customer.setPhone(request.phone());
        customer.setAddress(request.address());
        customer.setCity(request.city());
        customer.setPostalCode(request.postalCode());
        customer.setCountry(request.country());
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase();
    }

    private Customer getCustomer(Long id) {
        return customerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Client introuvable : " + id));
    }
}
