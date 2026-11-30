package com.example.bank.model;

import java.math.BigDecimal;

public record AccountMetric(AccountType type, AccountStatus status, long accountCount, BigDecimal totalBalance) { }
