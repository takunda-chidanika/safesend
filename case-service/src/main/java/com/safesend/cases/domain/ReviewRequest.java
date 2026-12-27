package com.safesend.cases.domain;

import java.util.UUID;

/** Fraud asks for a person to decide about this payment. */
public record ReviewRequest(UUID eventId, UUID correlationId, HeldPayment payment) { }
