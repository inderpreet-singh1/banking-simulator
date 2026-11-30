package com.example.bank.model;

import java.math.BigDecimal;
import java.time.Instant;

public final class SavingsAccount extends BankAccount {
    public static final BigDecimal MINIMUM_BALANCE = new BigDecimal("500.00");

    public SavingsAccount(long number, String owner, BigDecimal balance, AccountStatus status, Instant createdAt) {
        super(number, owner, balance, status, createdAt);
    }

    @Override public AccountType type() { return AccountType.SAVINGS; }
    @Override public BigDecimal minimumBalance() { return MINIMUM_BALANCE; }
}
