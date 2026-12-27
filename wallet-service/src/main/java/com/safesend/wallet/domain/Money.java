package com.safesend.wallet.domain;

import java.math.BigDecimal;

/** An amount in US dollars, never negative, with exactly two decimals. */
public record Money(BigDecimal amount) {

    public static final String CURRENCY = "USD";
    private static final int DECIMALS = 2;
    private static final int MAX_DIGITS = 15;

    public Money {
        if (amount.scale() != DECIMALS || amount.precision() > MAX_DIGITS || amount.signum() < 0) {
            throw new IllegalArgumentException("Money needs two decimals, at most 13 digits before the point, and no minus");
        }
    }

    public Money plus(Money other) {
        return new Money(amount.add(other.amount));
    }

    public Money minus(Money other) {
        return new Money(amount.subtract(other.amount));
    }

    public boolean isLessThan(Money other) {
        return amount.compareTo(other.amount) < 0;
    }

    public boolean isZero() {
        return amount.signum() == 0;
    }

    @Override
    public String toString() {
        return amount.toPlainString();
    }
}
