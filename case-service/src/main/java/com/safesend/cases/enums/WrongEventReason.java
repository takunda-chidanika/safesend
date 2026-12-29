package com.safesend.cases.enums;

/**
 * Why an event was set aside. The other services use the same codes. Only the wallet uses UNKNOWN_TRANSFER, because this
 * service learns of a payment only from the event.
 */
public enum WrongEventReason {
    UNREADABLE_EVENT, UNKNOWN_TRANSFER, DETAILS_DO_NOT_MATCH, EVENT_ID_REUSED
}
