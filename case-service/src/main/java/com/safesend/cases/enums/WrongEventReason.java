package com.safesend.cases.enums;

/**
 * Why an event was set aside. The other services use the same codes. The wallet also has UNKNOWN_TRANSFER. This service
 * has no such reason, because it learns of a payment only from the event.
 */
public enum WrongEventReason {
    UNREADABLE_EVENT, DETAILS_DO_NOT_MATCH, EVENT_ID_REUSED
}
