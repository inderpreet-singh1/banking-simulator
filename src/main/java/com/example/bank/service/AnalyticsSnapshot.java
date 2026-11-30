package com.example.bank.service;

import com.example.bank.model.AccountMetric;
import com.example.bank.model.DailyTransactionMetric;
import com.example.bank.model.TransactionStatus;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public record AnalyticsSnapshot(LocalDate from, LocalDate through,
                                Map<TransactionStatus, Long> statusCounts,
                                List<DailyTransactionMetric> dailyTransactions,
                                List<AccountMetric> accountMetrics) { }
