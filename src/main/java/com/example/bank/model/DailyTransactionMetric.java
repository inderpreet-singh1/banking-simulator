package com.example.bank.model;

import java.math.BigDecimal;
import java.time.LocalDate;

public record DailyTransactionMetric(LocalDate date, TransactionType type, long successfulCount,
                                     long failedCount, BigDecimal successfulAmount) { }
