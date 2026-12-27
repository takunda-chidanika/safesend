package com.safesend.cases.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Fraud asks for a person to decide about this payment. The time is not one of the payment's details, so a repeat with
 * another time is still a repeat. The payment to decide about is the same, and an error would hold back others.
 */
public record ReviewRequest(UUID eventId, UUID correlationId, Instant heldSince, HeldPayment payment) { }
