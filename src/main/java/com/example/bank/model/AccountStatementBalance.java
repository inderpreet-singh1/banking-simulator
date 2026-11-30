package com.example.bank.model;

import java.math.BigDecimal;

public record AccountStatementBalance(long accountNumber, BigDecimal openingBalance, BigDecimal closingBalance) { }
