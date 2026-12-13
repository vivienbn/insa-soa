package com.ecommerce.inventory.model;

public enum ReservationStatus {
    /** Stock insuffisant : ligne en attente d'approvisionnement (rien n'est décrémenté) */
    PENDING,
    /** Stock décrémenté et réservé pour la commande */
    RESERVED,
    /** Commande expédiée : la réservation est définitivement consommée */
    SHIPPED,
    /** Réservation rendue au stock (commande annulée ou modifiée) */
    RELEASED,
    /** Attente abandonnée (commande annulée ou modifiée avant approvisionnement) */
    CANCELLED
}
