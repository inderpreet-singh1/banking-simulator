package com.example.bank.service;

import com.example.bank.model.FraudAlert;
import com.example.bank.model.TransactionRecord;
import com.example.bank.model.TransactionStatus;
import com.example.bank.model.TransactionType;

import java.util.List;
import java.util.Map;

public record MonitoringSnapshot(int activeCount, List<String> activeThreads, List<ActiveOperation> activeOperations,
                                 Map<TransactionStatus, Long> statusCounts,
                                 Map<TransactionType, Long> typeCounts,
                                 List<TransactionRecord> recentTransactions,
                                 List<FraudAlert> fraudAlerts,
                                 PerformanceMetrics performance) { }
