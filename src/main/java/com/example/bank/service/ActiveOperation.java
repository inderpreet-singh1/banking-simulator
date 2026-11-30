package com.example.bank.service;

import com.example.bank.model.TransactionType;

import java.math.BigDecimal;
import java.time.Instant;

public record ActiveOperation(String requestId, TransactionType type, Long sourceAccount, Long destinationAccount,
                              BigDecimal amount, String threadName, String status, Instant startedAt) { }
