package com.safesend.wallet.domain;

import java.util.UUID;

public record OutboxEvent(long id, UUID eventId, String topic, String messageKey, String payload) { }
