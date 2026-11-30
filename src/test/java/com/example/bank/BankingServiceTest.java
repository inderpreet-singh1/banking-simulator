package com.example.bank;

import com.example.bank.dao.AccountDao;
import com.example.bank.dao.AccountRepository;
import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.InsufficientFundsException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.*;
import com.example.bank.service.AuthService;
import com.example.bank.service.BankingService;
import com.example.bank.service.FraudDetectionService;
import com.example.bank.service.TransactionLimitPolicy;
import com.example.bank.service.UserPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class BankingServiceTest {
    @TempDir Path tempDir;
    private Database database;
    private BankingService banking;
    private AuthService auth;
    private UserPrincipal customer;
    private UserPrincipal admin;

    @BeforeEach
    void setUp() {
        database = new Database("jdbc:h2:mem:bank_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        database.initialize();
        auth = new AuthService(database);
        auth.register("customer", "CustomerPass!2026".toCharArray());
        auth.seedIfMissing("admin", "AdminPass!2026".toCharArray(), Role.ADMIN);
        customer = auth.login("customer", "CustomerPass!2026".toCharArray());
        admin = auth.login("admin", "AdminPass!2026".toCharArray());
        banking = new BankingService(database);
    }

    private BankAccount openTestAccount(BankingService service, String owner, AccountType type,
                                        BigDecimal opening, UserPrincipal actor) {
        if (actor.role() == Role.CUSTOMER) {
            var pins = new com.example.bank.service.PinService(database, null);
            if (!pins.hasPin(actor)) pins.setPin(actor, "2468".toCharArray(), "2468".toCharArray());
        }
        return service.createAccount(owner, type, opening, actor);
    }

    @Test
    void failedWithdrawalIsRecordedAndDoesNotChangeBalance() {
        BankAccount savings = openTestAccount(banking, "customer", AccountType.SAVINGS, money("500.00"), customer);

        assertThrows(InsufficientFundsException.class,
                () -> banking.withdraw(savings.accountNumber(), money("0.01"), customer));

        assertEquals(money("500.00"), banking.getAccount(savings.accountNumber(), customer).balance());
        List<TransactionRecord> transactions = banking.statement(savings.accountNumber(), null, null, null, customer);
        assertEquals(TransactionStatus.FAILED, transactions.get(0).status());
        assertTrue(transactions.get(0).failureReason().contains("minimum"));
    }

    @Test
    void adminCanReverseDepositAndTransferOnceWithBalancedLedger() {
        BankAccount source = openTestAccount(banking, "customer", AccountType.CURRENT, money("100.00"), customer);
        TransactionRecord deposit = banking.deposit(source.accountNumber(), money("25.00"), customer);
        assertThrows(AuthorizationException.class, () -> banking.reverseTransaction(deposit.id(), customer));

        TransactionRecord depositReversal = banking.reverseTransaction(deposit.id(), admin);
        assertEquals(TransactionType.REVERSAL, depositReversal.type());
        assertEquals("REVERSAL:" + deposit.id(), depositReversal.details());
        assertEquals(money("100.00"), banking.getAccount(source.accountNumber(), customer).balance());
        assertThrows(ValidationException.class, () -> banking.reverseTransaction(deposit.id(), admin));

        auth.register("reversalrecipient", "ReversalRecipient!2026".toCharArray());
        UserPrincipal recipient = auth.login("reversalrecipient", "ReversalRecipient!2026".toCharArray());
        BankAccount target = openTestAccount(banking, "reversalrecipient", AccountType.CURRENT, money("20.00"), recipient);
        TransactionRecord transfer = banking.transfer(source.accountNumber(), target.accountNumber(), money("10.00"), customer);
        banking.reverseTransaction(transfer.id(), admin);
        assertEquals(money("100.00"), banking.getAccount(source.accountNumber(), customer).balance());
        assertEquals(money("20.00"), banking.getAccount(target.accountNumber(), recipient).balance());
        assertTrue(banking.reconcile(admin).isBalanced());
    }

    @Test
    void simultaneousServiceInstancesCannotReverseTheSameTransactionTwice() throws Exception {
        auth.register("concurrentrefund", "ConcurrentRefund!2026".toCharArray());
        UserPrincipal recipient = auth.login("concurrentrefund", "ConcurrentRefund!2026".toCharArray());
        BankAccount source = openTestAccount(banking, "customer", AccountType.CURRENT, money("100.00"), customer);
        BankAccount destination = openTestAccount(banking, "concurrentrefund", AccountType.CURRENT, money("0.00"), recipient);
        TransactionRecord transfer = banking.transfer(source.accountNumber(), destination.accountNumber(), money("30.00"), customer);
        BankingService secondInstance = new BankingService(database);
        CountDownLatch start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> { start.await(); try { banking.reverseTransaction(transfer.id(), admin); return true; } catch (ValidationException e) { return false; } });
            var second = executor.submit(() -> { start.await(); try { secondInstance.reverseTransaction(transfer.id(), admin); return true; } catch (ValidationException e) { return false; } });
            start.countDown();
            assertEquals(1, (first.get(15, TimeUnit.SECONDS) ? 1 : 0) + (second.get(15, TimeUnit.SECONDS) ? 1 : 0));
        } finally { executor.shutdownNow(); }
        assertEquals(money("100.00"), banking.getAccount(source.accountNumber(), customer).balance());
        assertEquals(money("0.00"), banking.getAccount(destination.accountNumber(), recipient).balance());
        assertTrue(banking.reconcile(admin).isBalanced());
    }

    @Test
    void transferIsAllOrNothingWhenFundsAreInsufficient() {
        BankAccount from = openTestAccount(banking, "customer", AccountType.CURRENT, money("10.00"), customer);
        BankAccount to = openTestAccount(banking, "customer", AccountType.SAVINGS, money("500.00"), customer);

        assertThrows(InsufficientFundsException.class,
                () -> banking.transfer(from.accountNumber(), to.accountNumber(), money("11.00"), customer));

        assertEquals(money("10.00"), banking.getAccount(from.accountNumber(), customer).balance());
        assertEquals(money("500.00"), banking.getAccount(to.accountNumber(), customer).balance());
        assertEquals(TransactionStatus.FAILED,
                banking.statement(from.accountNumber(), null, null, null, customer).get(0).status());
    }

    @Test
    void invalidAmountsAreRejectedAndLogged() {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("0.00"), customer);
        assertThrows(ValidationException.class, () -> banking.deposit(account.accountNumber(), money("-1.00"), customer));
        assertThrows(ValidationException.class, () -> banking.deposit(account.accountNumber(), money("1.001"), customer));
        assertEquals(2, banking.statement(account.accountNumber(), null, null, null, customer).stream()
                .filter(t -> t.status() == TransactionStatus.FAILED).count());
        assertEquals(money("0.00"), banking.getAccount(account.accountNumber(), customer).balance());
    }

    @Test
    void customersCannotSeeOrMoveAnotherUsersMoney() {
        AuthService auth = new AuthService(database);
        auth.register("othercustomer", "OtherCustomer!2026".toCharArray());
        UserPrincipal other = auth.login("othercustomer", "OtherCustomer!2026".toCharArray());
        BankAccount account = openTestAccount(banking, "othercustomer", AccountType.CURRENT, money("20.00"), other);

        assertThrows(ValidationException.class, () -> banking.getAccount(account.accountNumber(), customer));
        assertThrows(ValidationException.class, () -> banking.withdraw(account.accountNumber(), money("1.00"), customer));
        assertTrue(banking.accounts(customer).isEmpty());
    }

    @Test
    void customerCanTransferToAnotherCustomerAndBothCanSeeTheTransaction() {
        auth.register("othercustomer", "OtherCustomer!2026".toCharArray());
        UserPrincipal other = auth.login("OTHERCUSTOMER", "OtherCustomer!2026".toCharArray());
        BankAccount from = openTestAccount(banking, "customer", AccountType.CURRENT, money("100.00"), customer);
        BankAccount to = openTestAccount(banking, "othercustomer", AccountType.CURRENT, money("0.00"), other);

        TransactionRecord transfer = banking.transfer(from.accountNumber(), to.accountNumber(), money("25.00"), customer);

        assertEquals(money("75.00"), banking.getAccount(from.accountNumber(), customer).balance());
        assertEquals(money("25.00"), banking.getAccount(to.accountNumber(), other).balance());
        assertEquals(transfer.id(), banking.findTransaction(transfer.id(), other).id());
    }

    @Test
    void failedAttemptsAgainstAnotherCustomerDoNotPolluteTheirStatement() {
        auth.register("othercustomer", "OtherCustomer!2026".toCharArray());
        UserPrincipal other = auth.login("othercustomer", "OtherCustomer!2026".toCharArray());
        BankAccount otherAccount = openTestAccount(banking, "othercustomer", AccountType.CURRENT, money("20.00"), other);

        assertThrows(ValidationException.class,
                () -> banking.withdraw(otherAccount.accountNumber(), money("1.00"), customer));

        assertTrue(banking.statement(otherAccount.accountNumber(), null, null, TransactionStatus.FAILED, other).isEmpty());
        TransactionRecord aliceAudit = banking.statement(null, null, null, TransactionStatus.FAILED, customer).get(0);
        assertThrows(ValidationException.class, () -> banking.findTransaction(aliceAudit.id(), other));
    }

    @Test
    void customersReceiveGenericErrorForFrozenTransferDestination() {
        auth.register("othercustomer", "OtherCustomer!2026".toCharArray());
        UserPrincipal other = auth.login("othercustomer", "OtherCustomer!2026".toCharArray());
        BankAccount from = openTestAccount(banking, "customer", AccountType.CURRENT, money("10.00"), customer);
        BankAccount to = openTestAccount(banking, "othercustomer", AccountType.CURRENT, money("0.00"), other);
        banking.changeStatus(to.accountNumber(), AccountStatus.FROZEN, admin);

        ValidationException error = assertThrows(ValidationException.class,
                () -> banking.transfer(from.accountNumber(), to.accountNumber(), money("1.00"), customer));
        assertEquals("Account " + to.accountNumber() + " cannot receive transfers.", error.getMessage());
    }

    @Test
    void unknownAndWrongPasswordsHaveSameMessageAndFailuresLockForOneMinute() {
        auth.register("knownperson", "KnownPerson!2026".toCharArray());
        String unknown = assertThrows(AuthorizationException.class,
                () -> auth.login("missingperson", "WrongPassword!2026".toCharArray())).getMessage();
        String wrong = assertThrows(AuthorizationException.class,
                () -> auth.login("KNOWNPERSON", "WrongPassword!2026".toCharArray())).getMessage();
        assertEquals(unknown, wrong);
        for (int i = 0; i < 4; i++)
            assertThrows(AuthorizationException.class, () -> auth.login("knownperson", "WrongPassword!2026".toCharArray()));
        assertThrows(AuthorizationException.class,
                () -> auth.login("knownperson", "KnownPerson!2026".toCharArray()));
    }

    @Test
    void loginLockoutSurvivesAuthServiceRestartAndAuditDoesNotStoreUnknownInput() throws Exception {
        auth.register("persistentlogin", "PersistentLogin!2026".toCharArray());
        try (Connection connection = database.connection();
             var statement = connection.prepareStatement("SELECT COUNT(*) FROM schema_version WHERE version IN (2,3,4)");
             var row = statement.executeQuery()) {
            assertTrue(row.next());
            assertEquals(3, row.getInt(1));
        }
        for (int i = 0; i < 5; i++)
            assertThrows(AuthorizationException.class,
                    () -> auth.login("persistentlogin", "WrongPass!2026".toCharArray()));
        AuthService restarted = new AuthService(database);
        assertThrows(AuthorizationException.class,
                () -> restarted.login("PERSISTENTLOGIN", "PersistentLogin!2026".toCharArray()));

        assertThrows(AuthorizationException.class,
                () -> restarted.login("not-a-real-user", "SecretTypedAsUsername!2026".toCharArray()));
        String hash = com.example.bank.dao.SecurityAuditDao.identityHash("not-a-real-user");
        try (Connection connection = database.connection();
             var statement = connection.prepareStatement(
                     "SELECT username,event_type FROM security_audit_event WHERE identity_hash=? ORDER BY event_id DESC LIMIT 1")) {
            statement.setString(1, hash);
            try (var row = statement.executeQuery()) {
                assertTrue(row.next());
                assertEquals("<unknown user>", row.getString("username"));
                assertEquals("LOGIN_FAILED", row.getString("event_type"));
            }
        }

        try (Connection connection = database.connection();
             var statement = connection.prepareStatement(
                     "UPDATE auth_login_state SET failure_started=DATEADD('SECOND',-61,CURRENT_TIMESTAMP),locked_until=NULL WHERE identity_hash=?")) {
            statement.setString(1, com.example.bank.dao.SecurityAuditDao.identityHash("persistentlogin"));
            statement.executeUpdate();
        }
        assertEquals("persistentlogin", restarted.login("persistentlogin", "PersistentLogin!2026".toCharArray()).username());
    }

    @Test
    void usernamesAreCaseInsensitiveAndDuplicateCaseVariantsAreRejected() {
        auth.register("MixedName", "MixedName!Pass2026".toCharArray());
        assertEquals("mixedname", auth.login("MIXEDNAME", "MixedName!Pass2026".toCharArray()).username());
        assertThrows(ValidationException.class,
                () -> auth.register("mixedname", "AnotherPass!2026".toCharArray()));
    }

    @Test
    void customerCannotSearchAnotherUsersTransactionId() {
        auth.register("othercustomer", "OtherCustomer!2026".toCharArray());
        UserPrincipal other = auth.login("othercustomer", "OtherCustomer!2026".toCharArray());
        BankAccount account = openTestAccount(banking, "othercustomer", AccountType.CURRENT, money("0.00"), other);
        TransactionRecord transaction = banking.deposit(account.accountNumber(), money("1.00"), other);
        assertThrows(ValidationException.class, () -> banking.findTransaction(transaction.id(), customer));
    }

    @Test
    void concurrentDepositsDoNotLoseUpdates() throws Exception {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("0.00"), customer);
        var pool = Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 200; i++) tasks.add(() -> { banking.deposit(account.accountNumber(), money("1.00"), customer); return null; });
            for (var result : pool.invokeAll(tasks)) result.get(30, TimeUnit.SECONDS);
        } finally { pool.shutdownNow(); }
        assertEquals(money("200.00"), banking.getAccount(account.accountNumber(), customer).balance());
    }

    @Test
    void thousandConcurrentDepositsPreserveEveryUpdate() throws Exception {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("0.00"), customer);
        int transactionCount = 1_000;
        CountDownLatch start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(16);
        try {
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < transactionCount; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    banking.deposit(account.accountNumber(), money("1.00"), customer);
                    return null;
                }));
            }
            start.countDown();
            for (var future : futures) future.get(120, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "Stress-test workers did not stop");
        }
        assertEquals(money("1000.00"), banking.getAccount(account.accountNumber(), customer).balance());
        assertEquals(transactionCount,
                banking.statement(account.accountNumber(), null, null, null, customer).stream()
                        .filter(tx -> tx.status() == TransactionStatus.SUCCESS && tx.type() == TransactionType.DEPOSIT).count());
    }

    @Test
    void doubleEntryLedgerBalancesAndAccountBalancesReconcile() {
        BankAccount source = openTestAccount(banking, "customer", AccountType.CURRENT, money("100.00"), customer);
        BankAccount destination = openTestAccount(banking, "customer", AccountType.SAVINGS, money("500.00"), customer);
        banking.deposit(source.accountNumber(), money("15.00"), customer);
        banking.withdraw(source.accountNumber(), money("5.00"), customer);
        banking.transfer(source.accountNumber(), destination.accountNumber(), money("20.00"), customer);

        ReconciliationReport report = banking.reconcile(admin);
        assertTrue(report.isBalanced());
        assertEquals(0, report.totalDebits().compareTo(report.totalCredits()));
        assertTrue(report.variances().isEmpty());

        try (Connection connection = database.connection();
             var statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM ledger_entry e JOIN bank_transaction t ON t.transaction_id=e.transaction_id WHERE t.status='SUCCESS' AND t.transaction_type IN ('OPEN_ACCOUNT','DEPOSIT','WITHDRAW','TRANSFER')");
             var rows = statement.executeQuery()) {
            assertTrue(rows.next());
            assertEquals(10, rows.getLong(1));
        } catch (SQLException e) {
            fail("Could not verify double-entry postings", e);
        }
    }

    @Test
    void reconciliationFindsBalanceDriftAndIsAdminOnly() throws Exception {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("50.00"), customer);
        assertThrows(AuthorizationException.class, () -> banking.reconcile(customer));
        try (Connection connection = database.connection();
             var statement = connection.prepareStatement("UPDATE bank_account SET balance=balance+1.00 WHERE account_no=?")) {
            statement.setLong(1, account.accountNumber());
            assertEquals(1, statement.executeUpdate());
        }
        ReconciliationReport report = banking.reconcile(admin);
        assertFalse(report.isBalanced());
        assertEquals(1, report.variances().size());
        assertEquals(money("1.00"), report.variances().get(0).variance());
    }

    @Test
    void versionedLedgerMigrationBackfillsExistingTransactions() throws Exception {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("50.00"), customer);
        try (Connection connection = database.connection(); var statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM ledger_entry");
            statement.executeUpdate("DELETE FROM schema_version WHERE version=1");
        }

        database.initialize();

        assertTrue(banking.reconcile(admin).isBalanced());
        try (Connection connection = database.connection();
             var statement = connection.prepareStatement("SELECT COUNT(*) FROM schema_version WHERE version=1");
             var rows = statement.executeQuery()) {
            assertTrue(rows.next());
            assertEquals(1, rows.getLong(1));
        }
        assertEquals(money("50.00"), banking.getAccount(account.accountNumber(), customer).balance());
    }

    @Test
    void transactionHistoryPagesRetainFiltersAndStableOrdering() {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("1.00"), customer);
        for (int i = 0; i < 5; i++) banking.deposit(account.accountNumber(), money("1.00"), customer);

        TransactionPage first = banking.statementPage(account.accountNumber(), null, null, null, 0, 2, customer);
        TransactionPage second = banking.statementPage(account.accountNumber(), null, null, null, 1, 2, customer);
        TransactionPage third = banking.statementPage(account.accountNumber(), null, null, null, 2, 2, customer);
        List<String> pagedIds = new ArrayList<>();
        first.transactions().forEach(row -> pagedIds.add(row.id()));
        second.transactions().forEach(row -> pagedIds.add(row.id()));
        third.transactions().forEach(row -> pagedIds.add(row.id()));

        assertEquals(6, first.totalRecords());
        assertEquals(3, first.totalPages());
        assertEquals(2, second.pageSize());
        assertEquals(banking.statement(account.accountNumber(), null, null, null, customer).stream()
                .map(TransactionRecord::id).toList(), pagedIds);
        assertEquals(0, banking.statementPage(account.accountNumber(), null, null, TransactionStatus.FAILED, 0, 10, customer)
                .totalRecords());
        assertThrows(ValidationException.class,
                () -> banking.statementPage(account.accountNumber(), null, null, null, -1, 2, customer));
        assertThrows(ValidationException.class,
                () -> banking.statementPage(account.accountNumber(), null, null, null, 0, 101, customer));
    }

    @Test
    void transactionLimitsApplyPerMovementAndPerDay() {
        TransactionLimitPolicy policy = new TransactionLimitPolicy(money("20.00"), money("25.00"));
        BankingService limited = new BankingService(database, new AccountDao(), new FraudDetectionService(database), policy);
        BankAccount account = openTestAccount(limited, "customer", AccountType.CURRENT, money("50.00"), customer);

        limited.deposit(account.accountNumber(), money("20.00"), customer);
        assertThrows(ValidationException.class, () -> limited.deposit(account.accountNumber(), money("21.00"), customer));
        assertThrows(ValidationException.class, () -> limited.withdraw(account.accountNumber(), money("6.00"), customer));
        assertEquals(money("70.00"), limited.getAccount(account.accountNumber(), customer).balance());
    }

    @Test
    void concurrentServiceInstancesCannotExceedDailyLimit() throws Exception {
        TransactionLimitPolicy policy = new TransactionLimitPolicy(money("20.00"), money("20.00"));
        BankingService first = new BankingService(database, new AccountDao(), new FraudDetectionService(database), policy);
        BankingService second = new BankingService(database, new AccountDao(), new FraudDetectionService(database), policy);
        BankAccount account = openTestAccount(first, "customer", AccountType.CURRENT, money("0.00"), customer);
        CountDownLatch start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> {
                start.await();
                try { first.deposit(account.accountNumber(), money("15.00"), customer); return true; }
                catch (ValidationException expected) { return false; }
            });
            var b = pool.submit(() -> {
                start.await();
                try { second.deposit(account.accountNumber(), money("15.00"), customer); return true; }
                catch (ValidationException expected) { return false; }
            });
            start.countDown();
            assertNotEquals(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
        assertEquals(money("15.00"), first.getAccount(account.accountNumber(), customer).balance());
    }

    @Test
    void oppositeDirectionTransfersUseOrderedLocksAndPreserveMoney() throws Exception {
        BankAccount a = openTestAccount(banking, "customer", AccountType.CURRENT, money("1000.00"), customer);
        BankAccount b = openTestAccount(banking, "customer", AccountType.SAVINGS, money("1000.00"), customer);
        var pool = Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                boolean forward = i % 2 == 0;
                tasks.add(() -> { banking.transfer(forward ? a.accountNumber() : b.accountNumber(),
                        forward ? b.accountNumber() : a.accountNumber(), money("1.00"), customer); return null; });
            }
            for (var result : pool.invokeAll(tasks, 30, TimeUnit.SECONDS)) {
                assertTrue(!result.isCancelled(), "Concurrent transfer timed out");
                result.get(30, TimeUnit.SECONDS);
            }
        } finally { pool.shutdownNow(); }
        long[] deadlocked = java.lang.management.ManagementFactory.getThreadMXBean().findDeadlockedThreads();
        assertNull(deadlocked, "Opposite-direction transfers must not leave JVM threads deadlocked.");
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(money("2000.00"), banking.getAccount(a.accountNumber(), customer).balance()
                .add(banking.getAccount(b.accountNumber(), customer).balance()));
        assertEquals(money("1000.00"), banking.getAccount(a.accountNumber(), customer).balance());
    }

    @Test
    void interruptedAccountLockWaitRestoresInterruptStatus() throws Exception {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("0.00"), customer);
        AccountDao delegate = new AccountDao();
        CountDownLatch firstOperationHasLock = new CountDownLatch(1);
        CountDownLatch releaseFirstOperation = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean blockFirstRead = new java.util.concurrent.atomic.AtomicBoolean(true);
        AccountRepository blocking = new AccountRepository() {
            @Override public long insert(Connection c, String owner, AccountType type, BigDecimal balance) throws SQLException {
                return delegate.insert(c, owner, type, balance);
            }
            @Override public BankAccount find(Connection c, long number, boolean lock) throws SQLException {
                if (lock && blockFirstRead.compareAndSet(true, false)) {
                    firstOperationHasLock.countDown();
                    try {
                        if (!releaseFirstOperation.await(5, TimeUnit.SECONDS)) throw new SQLException("Test lock release timed out.");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new SQLException("Test lock wait interrupted.", e);
                    }
                }
                return delegate.find(c, number, lock);
            }
            @Override public void updateBalance(Connection c, long number, BigDecimal balance) throws SQLException { delegate.updateBalance(c, number, balance); }
            @Override public List<BankAccount> list(Connection c, String owner) throws SQLException { return delegate.list(c, owner); }
            @Override public boolean userExists(Connection c, String username) throws SQLException { return delegate.userExists(c, username); }
            @Override public boolean owns(Connection c, Long accountNumber, String username) throws SQLException { return delegate.owns(c, accountNumber, username); }
            @Override public void updateStatus(Connection c, long accountNumber, AccountStatus status) throws SQLException { delegate.updateStatus(c, accountNumber, status); }
        };
        BankingService lockedService = new BankingService(database, blocking);
        var first = Executors.newSingleThreadExecutor();
        var firstTask = first.submit(() -> lockedService.deposit(account.accountNumber(), money("1.00"), customer));
        Thread waiter = null;
        CountDownLatch waiterStarted = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean interruptRestored = new java.util.concurrent.atomic.AtomicBoolean();
        Thread second = new Thread(() -> {
            waiterStarted.countDown();
            try { lockedService.deposit(account.accountNumber(), money("1.00"), customer); }
            catch (BankException expected) { interruptRestored.set(Thread.currentThread().isInterrupted()); }
        }, "interrupted-account-lock-test");
        try {
            assertTrue(firstOperationHasLock.await(5, TimeUnit.SECONDS));
            second.start(); waiter = second;
            assertTrue(waiterStarted.await(5, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (second.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) Thread.yield();
            assertEquals(Thread.State.TIMED_WAITING, second.getState(), "Second operation should be waiting for the striped account lock.");
            second.interrupt();
            second.join(5_000);
            assertFalse(second.isAlive(), "Interrupted lock waiter should stop promptly.");
            assertTrue(interruptRestored.get(), "The interrupted status must be restored after the lock wait is cancelled.");
        } finally {
            releaseFirstOperation.countDown();
            if (waiter != null) waiter.join(5_000);
            assertEquals(money("1.00"), firstTask.get(10, TimeUnit.SECONDS).amount());
            first.shutdownNow();
            assertTrue(first.awaitTermination(10, TimeUnit.SECONDS));
        }
        assertEquals(money("1.00"), banking.getAccount(account.accountNumber(), customer).balance());
    }

    @Test
    void adminCanChangeStatusAndInactiveAccountsRejectOperations() {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("10.00"), customer);
        TransactionRecord freeze = banking.changeStatus(account.accountNumber(), AccountStatus.FROZEN, admin);
        assertEquals("ACTIVE -> FROZEN", freeze.details());
        assertThrows(ValidationException.class, () -> banking.deposit(account.accountNumber(), money("1.00"), customer));
        assertEquals(AccountStatus.FROZEN, banking.getAccount(account.accountNumber(), customer).status());
        TransactionRecord reactivate = banking.changeStatus(account.accountNumber(), AccountStatus.ACTIVE, admin);
        assertEquals("FROZEN -> ACTIVE", reactivate.details());
    }

    @Test
    void parallelWithdrawalsCannotSpendTheSameBalanceTwice() throws Exception {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("100.00"), customer);
        var pool = Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Callable<Boolean>> tasks = new ArrayList<>();
            for (int i = 0; i < 30; i++) tasks.add(() -> {
                try { banking.withdraw(account.accountNumber(), money("10.00"), customer); return true; }
                catch (InsufficientFundsException expected) { return false; }
            });
            long succeeded = 0;
            for (var result : pool.invokeAll(tasks)) if (result.get(30, TimeUnit.SECONDS)) succeeded++;
            assertEquals(10, succeeded);
        } finally { pool.shutdownNow(); }
        assertEquals(money("0.00"), banking.getAccount(account.accountNumber(), customer).balance());
    }

    @Test
    void depositCannotOverflowDatabaseBalancePrecision() {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT,
                money("99999999999999999.99"), customer);
        ValidationException error = assertThrows(ValidationException.class,
                () -> banking.deposit(account.accountNumber(), money("0.01"), customer));
        assertTrue(error.getMessage().contains("account limit"));
        assertEquals(money("99999999999999999.99"), banking.getAccount(account.accountNumber(), customer).balance());
    }

    @Test
    void lockTimeoutIsRetriedOnceThroughTheInjectedAccountRepository() {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("0.00"), customer);
        AccountDao delegate = new AccountDao();
        AccountRepository flaky = new AccountRepository() {
            private boolean firstLock = true;
            @Override public long insert(Connection c, String owner, AccountType type, BigDecimal balance) throws SQLException { return delegate.insert(c, owner, type, balance); }
            @Override public BankAccount find(Connection c, long number, boolean lock) throws SQLException {
                if (lock && firstLock) { firstLock = false; throw new SQLException("simulated lock timeout", "HYT00", 50200); }
                return delegate.find(c, number, lock);
            }
            @Override public List<BankAccount> list(Connection c, String owner) throws SQLException { return delegate.list(c, owner); }
            @Override public boolean userExists(Connection c, String username) throws SQLException { return delegate.userExists(c, username); }
            @Override public boolean owns(Connection c, Long number, String username) throws SQLException { return delegate.owns(c, number, username); }
            @Override public void updateBalance(Connection c, long number, BigDecimal balance) throws SQLException { delegate.updateBalance(c, number, balance); }
            @Override public void updateStatus(Connection c, long number, AccountStatus status) throws SQLException { delegate.updateStatus(c, number, status); }
        };
        BankingService retrying = new BankingService(database, flaky);

        retrying.deposit(account.accountNumber(), money("1.00"), customer);

        assertEquals(money("1.00"), retrying.getAccount(account.accountNumber(), customer).balance());
        assertEquals(2, retrying.statement(account.accountNumber(), null, null, null, customer).size());
    }

    @Test
    void dateStatusAndAdminReportsFilterTransactionHistory() {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("0.00"), customer);
        banking.deposit(account.accountNumber(), money("2.00"), customer);
        assertThrows(InsufficientFundsException.class, () -> banking.withdraw(account.accountNumber(), money("5.00"), customer));
        var today = java.time.LocalDate.now();
        assertEquals(1, banking.statement(account.accountNumber(), today, today, TransactionStatus.FAILED, customer).size());
        assertTrue(banking.statement(account.accountNumber(), today.minusDays(1), today.minusDays(1), null, customer).isEmpty());
        assertThrows(AuthorizationException.class, () -> banking.transactionCounts(today, customer));
        var report = banking.transactionCounts(today, admin);
        assertTrue(report.get(TransactionStatus.SUCCESS) >= 1);
        assertTrue(report.get(TransactionStatus.FAILED) >= 1);
    }

    @Test
    void passwordCanBeChangedAndOnlyTheNewPasswordWorks() {
        AuthService auth = new AuthService(database);
        auth.changePassword(customer, "CustomerPass!2026".toCharArray(), "NewCustomer!2026".toCharArray());
        assertThrows(AuthorizationException.class,
                () -> auth.login("customer", "CustomerPass!2026".toCharArray()));
        assertEquals("customer", auth.login("customer", "NewCustomer!2026".toCharArray()).username());
    }

    @Test
    void configuredAdminPasswordReplacesExistingSeed() {
        auth.seedOrUpdate("admin", "ConfiguredAdmin!2026".toCharArray(), Role.ADMIN);
        assertFalse(auth.passwordMatches("admin", "AdminPass!2026".toCharArray()));
        assertTrue(auth.passwordMatches("admin", "ConfiguredAdmin!2026".toCharArray()));
    }

    @Test
    void fileDatabaseRetainsAccountsAndHistoryAfterReopen() {
        String url = "jdbc:h2:file:" + tempDir.resolve("persistent-bank") + ";LOCK_TIMEOUT=10000";
        Database first = new Database(url, "sa", "");
        first.initialize();
        AuthService firstAuth = new AuthService(first);
        firstAuth.register("persistent", "Persistent!Pass2026".toCharArray());
        UserPrincipal principal = firstAuth.login("persistent", "Persistent!Pass2026".toCharArray());
        BankingService firstBank = new BankingService(first);
        new com.example.bank.service.PinService(first, null).setPin(principal, "2468".toCharArray(), "2468".toCharArray());
        BankAccount account = firstBank.createAccount("persistent", AccountType.CURRENT, money("12.00"), principal);
        firstBank.deposit(account.accountNumber(), money("3.00"), principal);

        Database reopened = new Database(url, "sa", "");
        reopened.initialize();
        UserPrincipal reopenedPrincipal = new AuthService(reopened).login("persistent", "Persistent!Pass2026".toCharArray());
        BankingService reopenedBank = new BankingService(reopened);
        assertEquals(money("15.00"), reopenedBank.getAccount(account.accountNumber(), reopenedPrincipal).balance());
        assertEquals(2, reopenedBank.statement(account.accountNumber(), null, null, null, reopenedPrincipal).size());
    }

    @Test
    void sampleSeedIsIdempotentAndIncludesOpeningHistory() {
        auth.register("demo", "DemoCustomer!2026".toCharArray());
        UserPrincipal demo = auth.login("demo", "DemoCustomer!2026".toCharArray());
        database.runResourceScript("/sample-data.sql");
        banking.deposit(900000001L, money("1.00"), demo);
        database.runResourceScript("/sample-data.sql");

        assertEquals(money("5001.00"), banking.getAccount(900000001L, demo).balance());
        assertEquals(2, banking.statement(900000001L, null, null, null, demo).size());
    }

    private BigDecimal money(String amount) { return new BigDecimal(amount); }
}
