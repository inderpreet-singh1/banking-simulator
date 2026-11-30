package com.example.bank.service;

import com.example.bank.model.TransactionType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Collectors;

/** Tracks in-flight work for live operational dashboards. */
public final class TransactionMonitor {
    private final ConcurrentHashMap<String, TrackedOperation> active = new ConcurrentHashMap<>();
    private final AtomicInteger maximumConcurrent = new AtomicInteger();
    private final AtomicLong successes = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final LongAdder executionNanos = new LongAdder();
    private final AtomicLong maximumExecutionNanos = new AtomicLong();
    private final AtomicLong databaseOperations = new AtomicLong();
    private final LongAdder databaseNanos = new LongAdder();
    private final AtomicLong maximumDatabaseNanos = new AtomicLong();
    private final AtomicLong lockContentions = new AtomicLong();
    private final LongAdder contendedLockWaitNanos = new LongAdder();
    private final AtomicLong maximumLockWaitNanos = new AtomicLong();
    private final AtomicLong accountLockAcquisitions = new AtomicLong();
    private final LongAdder accountLockNanos = new LongAdder();
    private final AtomicLong maximumAccountLockNanos = new AtomicLong();
    private final long startedNanos = System.nanoTime();
    private final Object throughputLock = new Object();
    private final long[] throughputSeconds = new long[60];
    private final long[] throughputCounts = new long[60];

    public void begin(String requestId, TransactionType type, Long source, Long destination, BigDecimal amount) {
        active.put(requestId, new TrackedOperation(requestId, type, source, destination, amount,
                Thread.currentThread().getName(), "ACQUIRING_LOCKS", Instant.now(), System.nanoTime()));
        maximumConcurrent.accumulateAndGet(active.size(), Math::max);
    }

    public void status(String requestId, String status) {
        active.computeIfPresent(requestId, (key, current) -> current.withStatus(status));
    }

    public void finish(String requestId, boolean succeeded) {
        TrackedOperation operation = active.remove(requestId);
        if (operation == null) return;
        long ended = System.nanoTime();
        long elapsed = Math.max(0, ended - operation.startedNanos());
        executionNanos.add(elapsed);
        maximumExecutionNanos.accumulateAndGet(elapsed, Math::max);
        synchronized (throughputLock) {
            long second = ended / 1_000_000_000L;
            int bucket = Math.floorMod(second, throughputSeconds.length);
            if (throughputSeconds[bucket] != second) {
                throughputSeconds[bucket] = second;
                throughputCounts[bucket] = 0;
            }
            throughputCounts[bucket]++;
        }
        if (succeeded) successes.incrementAndGet(); else failures.incrementAndGet();
    }

    public void recordDatabaseResponse(long elapsedNanos) {
        long elapsed = Math.max(0, elapsedNanos);
        databaseOperations.incrementAndGet();
        databaseNanos.add(elapsed);
        maximumDatabaseNanos.accumulateAndGet(elapsed, Math::max);
    }

    public void recordLockWait(long elapsedNanos) {
        long elapsed = Math.max(0, elapsedNanos);
        maximumLockWaitNanos.accumulateAndGet(elapsed, Math::max);
        if (elapsed >= 1_000_000) {
            lockContentions.incrementAndGet();
            contendedLockWaitNanos.add(elapsed);
        }
    }

    public void recordAccountLockAcquisition(long elapsedNanos) {
        long elapsed = Math.max(0, elapsedNanos);
        accountLockAcquisitions.incrementAndGet();
        accountLockNanos.add(elapsed);
        maximumAccountLockNanos.accumulateAndGet(elapsed, Math::max);
    }

    public PerformanceMetrics performance() {
        long completed = successes.get() + failures.get();
        long execTotal = executionNanos.sum();
        long dbCount = databaseOperations.get();
        long dbTotal = databaseNanos.sum();
        long contentionCount = lockContentions.get();
        long elapsed = Math.max(1, System.nanoTime() - startedNanos);
        double tpsWindow = Math.min(60, elapsed / 1_000_000_000d);
        long now = System.nanoTime();
        long currentSecond = now / 1_000_000_000L;
        long recentCount = 0;
        synchronized (throughputLock) {
            for (int i = 0; i < throughputSeconds.length; i++)
                if (throughputSeconds[i] >= currentSecond - 59 && throughputSeconds[i] <= currentSecond)
                    recentCount += throughputCounts[i];
        }
        return new PerformanceMetrics(completed, successes.get(), failures.get(), maximumConcurrent.get(),
                millis(completed == 0 ? 0 : execTotal / completed), millis(maximumExecutionNanos.get()),
                recentCount / tpsWindow, dbCount,
                millis(dbCount == 0 ? 0 : dbTotal / dbCount), millis(maximumDatabaseNanos.get()),
                contentionCount, millis(contentionCount == 0 ? 0 : contendedLockWaitNanos.sum() / contentionCount),
                millis(maximumLockWaitNanos.get()), accountLockAcquisitions.get(),
                millis(accountLockAcquisitions.get() == 0 ? 0 : accountLockNanos.sum() / accountLockAcquisitions.get()),
                millis(maximumAccountLockNanos.get()));
    }

    private double millis(long nanos) { return nanos / 1_000_000d; }

    public List<ActiveOperation> activeOperations() {
        return active.values().stream()
                .sorted(Comparator.comparing(TrackedOperation::startedAt))
                .map(TrackedOperation::snapshot).toList();
    }

    public List<String> activeThreads() {
        Set<String> names = active.values().stream().map(TrackedOperation::threadName).collect(Collectors.toSet());
        return names.stream().sorted().toList();
    }

    private record TrackedOperation(String requestId, TransactionType type, Long source, Long destination,
                                    BigDecimal amount, String threadName, String status, Instant startedAt, long startedNanos) {
        private TrackedOperation withStatus(String next) {
            return new TrackedOperation(requestId, type, source, destination, amount, threadName, next, startedAt, startedNanos);
        }
        private ActiveOperation snapshot() {
            return new ActiveOperation(requestId, type, source, destination, amount, threadName, status, startedAt);
        }
    }
}
