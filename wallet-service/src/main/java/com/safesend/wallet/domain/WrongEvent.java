package com.safesend.wallet.domain;

import com.safesend.wallet.enums.WrongEventReason;

/**
 * The event itself is wrong, so trying it again does not help. Only this exception lets an event be set aside. Every
 * other one counts as an outage. The message ends up in the technical log, so it never holds a value from the event.
 */
public final class WrongEvent extends RuntimeException {

    private final WrongEventReason reason;

    public WrongEvent(WrongEventReason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public WrongEventReason reason() {
        return reason;
    }
}
