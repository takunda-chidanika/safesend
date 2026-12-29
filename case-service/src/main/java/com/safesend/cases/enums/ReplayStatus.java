package com.safesend.cases.enums;

/** OPEN: nobody asked to send it again. SENDING: asked, but Kafka has not confirmed it yet. SENT: Kafka has it. */
public enum ReplayStatus {
    OPEN, SENDING, SENT
}
