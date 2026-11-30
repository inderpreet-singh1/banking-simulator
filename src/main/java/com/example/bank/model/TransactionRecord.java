package com.example.bank.model;

import java.math.BigDecimal;
import java.time.Instant;

public record TransactionRecord(String id, TransactionType type, Long sourceAccount, Long destinationAccount,
                                BigDecimal amount, TransactionStatus status, String failureReason,
                                String details, String actorUsername, Instant createdAt) { }
