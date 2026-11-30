package com.example.bank.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

public abstract class BankAccount {
    private final long accountNumber;
    private final String ownerUsername;
    private final BigDecimal balance;
    private final AccountStatus status;
    private final Instant createdAt;

    protected BankAccount(long accountNumber, String ownerUsername, BigDecimal balance, AccountStatus status, Instant createdAt) {
        this.accountNumber = accountNumber;
        this.ownerUsername = ownerUsername;
        this.balance = balance == null ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_EVEN)
                : balance.setScale(2, RoundingMode.HALF_EVEN);
        this.status = status;
        this.createdAt = createdAt;
    }

    public long accountNumber() { return accountNumber; }
    public String ownerUsername() { return ownerUsername; }
    public BigDecimal balance() { return balance; }
    public AccountStatus status() { return status; }
    public Instant createdAt() { return createdAt; }
    public abstract AccountType type();
    public abstract BigDecimal minimumBalance();

    public static BankAccount create(long number, String owner, AccountType type, BigDecimal balance,
                                     AccountStatus status, Instant createdAt) {
        return switch (type) {
            case SAVINGS -> new SavingsAccount(number, owner, balance, status, createdAt);
            case CURRENT -> new CurrentAccount(number, owner, balance, status, createdAt);
        };
    }

    public boolean canWithdraw(BigDecimal amount) {
        if (amount == null) return false;
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_EVEN);
        return balance.subtract(normalized).compareTo(minimumBalance()) >= 0;
    }
}
