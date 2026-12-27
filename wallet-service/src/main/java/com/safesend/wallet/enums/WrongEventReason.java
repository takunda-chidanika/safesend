package com.safesend.wallet.enums;

/** Why an event was set aside. The other services use the same codes. */
public enum WrongEventReason {
    UNREADABLE_EVENT, UNKNOWN_TRANSFER, DETAILS_DO_NOT_MATCH, EVENT_ID_REUSED
}
