package com.safesend.wallet.domain;

/** Prints only its last four digits, so that it cannot leak through a log line or an error message. */
public record AccountNumber(String value) {

    private static final int VISIBLE_DIGITS = 4;

    public AccountNumber {
        if (!value.matches("[0-9]{10}")) {
            throw new IllegalArgumentException("An account number has 10 digits");
        }
    }

    @Override
    public String toString() {
        int hidden = value.length() - VISIBLE_DIGITS;
        return "*".repeat(hidden) + value.substring(hidden);
    }
}
