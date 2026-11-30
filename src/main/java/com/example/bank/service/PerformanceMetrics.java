package com.example.bank.service;

/** In-process timing and throughput metrics, scoped to the current application runtime. */
public record PerformanceMetrics(long completedTransactions, long successfulTransactions, long failedTransactions,
                                 int maximumConcurrentTransactions, double averageExecutionMillis,
                                 double maximumExecutionMillis, double transactionsPerSecond,
                                 long databaseOperations, double averageDatabaseMillis,
                                 double maximumDatabaseMillis, long lockContentions,
                                 double averageLockWaitMillis, double maximumLockWaitMillis,
                                 long accountLockAcquisitions, double averageAccountLockMillis,
                                 double maximumAccountLockMillis) { }
