package com.example.bank.service;

import java.math.BigDecimal;
import java.util.Objects;

/** Configurable gross movement limits; account creation and status changes are excluded. */
public record TransactionLimitPolicy(BigDecimal maximumPerTransaction, BigDecimal maximumPerDay) {
    public TransactionLimitPolicy {
        Objects.requireNonNull(maximumPerTransaction);
        Objects.requireNonNull(maximumPerDay);
        if (maximumPerTransaction.signum() <= 0 || maximumPerDay.signum() <= 0)
            throw new IllegalArgumentException("Transaction limits must be greater than zero.");
        if (maximumPerTransaction.scale() > 2 || maximumPerDay.scale() > 2)
            throw new IllegalArgumentException("Transaction limits must have at most two decimal places.");
    }

    public static TransactionLimitPolicy configured() {
        return new TransactionLimitPolicy(configuredAmount("BANK_MAX_TRANSACTION_AMOUNT", "50000.00"),
                configuredAmount("BANK_DAILY_TRANSACTION_LIMIT", "100000.00"));
    }

    private static BigDecimal configuredAmount(String name, String defaultValue) {
        String raw = System.getenv().getOrDefault(name, defaultValue);
        try {
            BigDecimal amount = new BigDecimal(raw.trim());
            if (amount.signum() <= 0 || amount.scale() > 2) throw new NumberFormatException();
            return amount.setScale(2);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(name + " must be a positive monetary amount with at most two decimal places.", e);
        }
    }
}
