package com.example.bank;

import com.example.bank.db.Database;
import com.example.bank.exception.InsufficientFundsException;
import com.example.bank.model.AccountType;
import com.example.bank.model.BankAccount;
import com.example.bank.model.TransactionRecord;
import com.example.bank.model.TransactionStatus;
import com.example.bank.service.AuthService;
import com.example.bank.service.BankingService;
import com.example.bank.service.UserPrincipal;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class ConcurrentDemo {
    private ConcurrentDemo() { }

    public static void run(Database database, AuthService auth) {
        BankingService banking = new BankingService(database);
        UserPrincipal admin = auth.login("admin", "DemoOnlyAdmin!2026".toCharArray());
        BankAccount a = banking.createAccount("admin", AccountType.CURRENT, new BigDecimal("10000.00"), admin);
        BankAccount b = banking.createAccount("admin", AccountType.CURRENT, new BigDecimal("10000.00"), admin);
        BigDecimal before = a.balance().add(b.balance());
        System.out.println("Concurrent load: 210 operations across 8 worker threads (including opposite-direction transfers)");
        System.out.printf("Before: account %d = %s, account %d = %s, total = %s%n",
                a.accountNumber(), a.balance(), b.accountNumber(), b.balance(), before);

        List<Callable<Boolean>> work = new ArrayList<>();
        for (int i = 0; i < 100; i++) work.add(() -> { banking.deposit(a.accountNumber(), new BigDecimal("10.00"), admin); return true; });
        for (int i = 0; i < 50; i++) work.add(() -> { banking.transfer(a.accountNumber(), b.accountNumber(), new BigDecimal("5.00"), admin); return true; });
        for (int i = 0; i < 20; i++) work.add(() -> { banking.transfer(b.accountNumber(), a.accountNumber(), new BigDecimal("5.00"), admin); return true; });
        for (int i = 0; i < 20; i++) work.add(() -> { banking.transfer(a.accountNumber(), b.accountNumber(), new BigDecimal("5.00"), admin); return true; });
        for (int i = 0; i < 20; i++) work.add(() -> { banking.withdraw(b.accountNumber(), new BigDecimal("2.00"), admin); return true; });
        long workloadStarted = System.nanoTime();
        List<Boolean> results = runAll(work);
        long workloadNanos = System.nanoTime() - workloadStarted;
        long successes = results.stream().filter(Boolean::booleanValue).count();
        if (successes != work.size()) throw new IllegalStateException("A concurrent transaction unexpectedly failed.");

        BankAccount afterA = banking.getAccount(a.accountNumber(), admin);
        BankAccount afterB = banking.getAccount(b.accountNumber(), admin);
        BigDecimal after = afterA.balance().add(afterB.balance());
        BigDecimal expectedA = new BigDecimal("10750.00");
        BigDecimal expectedB = new BigDecimal("10210.00");
        BigDecimal expectedTotal = before.add(new BigDecimal("960.00"));
        if (afterA.balance().compareTo(expectedA) != 0 || afterB.balance().compareTo(expectedB) != 0 ||
                after.compareTo(expectedTotal) != 0)
            throw new IllegalStateException("Concurrent balances did not match expected totals.");
        System.out.printf("After:  account %d = %s, account %d = %s, total = %s%n",
                a.accountNumber(), afterA.balance(), b.accountNumber(), afterB.balance(), after);
        System.out.printf("Transactions succeeded: %d/%d; total changed only by deposits minus withdrawals: %s%n",
                successes, work.size(), after.subtract(before));
        double elapsedSeconds = workloadNanos / 1_000_000_000.0;
        System.out.printf("Measured workload: %d transactions in %.3f seconds (%.2f tx/s wall-clock, 8 workers)%n",
                successes, elapsedSeconds, successes / elapsedSeconds);

        List<TransactionRecord> sampleHistory = banking.statement(a.accountNumber(), null, null, TransactionStatus.SUCCESS, admin);
        System.out.println("Sample atomic pre/post-transaction balance transitions:");
        sampleHistory.stream().limit(3).forEach(tx ->
                System.out.printf("  [%s] amount=%s | %s%n", tx.type(), tx.amount(), tx.details()));

        BankAccount contested = banking.createAccount("admin", AccountType.CURRENT, new BigDecimal("100.00"), admin);
        List<Callable<Boolean>> withdrawals = new ArrayList<>();
        for (int i = 0; i < 30; i++) withdrawals.add(() -> {
            try { banking.withdraw(contested.accountNumber(), new BigDecimal("10.00"), admin); return true; }
            catch (InsufficientFundsException expected) { return false; }
        });
        List<Boolean> outcomes = runAll(withdrawals);
        long paid = outcomes.stream().filter(Boolean::booleanValue).count();
        long rejected = outcomes.size() - paid;
        BigDecimal remaining = banking.getAccount(contested.accountNumber(), admin).balance();
        if (paid != 10 || rejected != 20 || remaining.compareTo(BigDecimal.ZERO) != 0)
            throw new IllegalStateException("Concurrent overdraw check did not preserve the account balance.");
        System.out.printf("Overdraw race: %d withdrawals succeeded, %d were rejected; final balance = %s%n", paid, rejected, remaining);
        var reconciliation = banking.reconcile(admin);
        if (!reconciliation.isBalanced()) throw new IllegalStateException("Concurrent ledger did not reconcile with account balances.");
        System.out.printf("Ledger reconciliation passed: debits = %s, credits = %s%n",
                reconciliation.totalDebits().toPlainString(), reconciliation.totalCredits().toPlainString());
        System.out.println("Balance checks passed; all transfers committed both account updates together.");
    }

    private static List<Boolean> runAll(List<Callable<Boolean>> work) {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Boolean>> futures = pool.invokeAll(work, 60, TimeUnit.SECONDS);
            List<Boolean> results = new ArrayList<>(futures.size());
            for (Future<Boolean> future : futures) {
                if (future.isCancelled()) throw new IllegalStateException("Concurrent demo timed out.");
                try { results.add(future.get()); }
                catch (ExecutionException e) { throw new IllegalStateException("A concurrent operation failed unexpectedly.", e.getCause()); }
            }
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Concurrent demo was interrupted.", e);
        } finally {
            pool.shutdown();
            try {
                if (!pool.awaitTermination(5, TimeUnit.SECONDS)) pool.shutdownNow();
            } catch (InterruptedException e) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }
}
