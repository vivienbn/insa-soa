package com.ecommerce.customer.dto;

import com.ecommerce.customer.model.Customer;

import java.time.LocalDateTime;

public record CustomerResponse(
        Long id,
        String firstName,
        String lastName,
        String email,
        String phone,
        String address,
        String city,
        String postalCode,
        String country,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public static CustomerResponse from(Customer c) {
        return new CustomerResponse(c.getId(), c.getFirstName(), c.getLastName(), c.getEmail(), c.getPhone(),
                c.getAddress(), c.getCity(), c.getPostalCode(), c.getCountry(), c.getCreatedAt(), c.getUpdatedAt());
    }
}
