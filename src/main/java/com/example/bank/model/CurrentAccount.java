package com.example.bank.model;

import java.math.BigDecimal;
import java.time.Instant;

public final class CurrentAccount extends BankAccount {
    private static final BigDecimal MINIMUM_BALANCE = BigDecimal.ZERO.setScale(2);

    public CurrentAccount(long number, String owner, BigDecimal balance, AccountStatus status, Instant createdAt) {
        super(number, owner, balance, status, createdAt);
    }

    @Override public AccountType type() { return AccountType.CURRENT; }
    @Override public BigDecimal minimumBalance() { return MINIMUM_BALANCE; }
}
