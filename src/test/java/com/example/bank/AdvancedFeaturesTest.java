package com.example.bank;

import com.example.bank.dao.AccountDao;
import com.example.bank.db.Database;
import com.example.bank.exception.IdempotencyConflictException;
import com.example.bank.exception.InsufficientFundsException;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.model.*;
import com.example.bank.service.BankingService;
import com.example.bank.service.MonitoringSnapshot;
import com.example.bank.service.FraudDetectionService;
import com.example.bank.service.PdfDocumentService;
import com.example.bank.service.CsvDocumentService;
import com.example.bank.service.XlsxDocumentService;
import com.example.bank.service.AuthService;
import com.example.bank.service.UserPrincipal;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AdvancedFeaturesTest {
    private Database database;
    private AuthService auth;
    private BankingService banking;
    private UserPrincipal customer;
    private UserPrincipal admin;

    @BeforeEach
    void setUp() {
        database = new Database("jdbc:h2:mem:features_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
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
    void concurrentIdempotencyReplaysDepositWithdrawalAndTransferExactlyOnce() throws Exception {
        BankAccount source = openTestAccount(banking, "customer", AccountType.CURRENT, money("100.00"), customer);
        auth.register("recipient", "RecipientPass!2026".toCharArray());
        UserPrincipal recipient = auth.login("recipient", "RecipientPass!2026".toCharArray());
        BankAccount destination = openTestAccount(banking, "recipient", AccountType.CURRENT, money("0.00"), recipient);

        List<TransactionRecord> deposits = parallel(24, () -> banking.deposit(source.accountNumber(), money("5.00"), customer, "deposit-once-0001"));
        assertSingleTransaction(deposits);
        assertEquals(money("105.00"), banking.getAccount(source.accountNumber(), customer).balance());

        List<TransactionRecord> withdrawals = parallel(24, () -> banking.withdraw(source.accountNumber(), money("5.00"), customer, "withdraw-once-0001"));
        assertSingleTransaction(withdrawals);
        assertEquals(money("100.00"), banking.getAccount(source.accountNumber(), customer).balance());

        List<TransactionRecord> transfers = parallel(24, () -> banking.transfer(source.accountNumber(), destination.accountNumber(), money("5.00"), customer, "transfer-once-0001"));
        assertSingleTransaction(transfers);
        assertEquals(money("95.00"), banking.getAccount(source.accountNumber(), customer).balance());
        assertEquals(money("5.00"), banking.getAccount(destination.accountNumber(), recipient).balance());
        assertEquals(1, banking.statement(source.accountNumber(), null, null, TransactionStatus.SUCCESS, customer).stream()
                .filter(tx -> tx.type() == TransactionType.DEPOSIT).count());
        assertEquals(1, banking.statement(source.accountNumber(), null, null, TransactionStatus.SUCCESS, customer).stream()
                .filter(tx -> tx.type() == TransactionType.WITHDRAW).count());
        assertEquals(1, banking.statement(source.accountNumber(), null, null, TransactionStatus.SUCCESS, customer).stream()
                .filter(tx -> tx.type() == TransactionType.TRANSFER).count());
    }

    @Test
    void adminIssuedPasswordResetTokenIsSingleUseAndChangesCredentials() throws Exception {
        assertThrows(AuthorizationException.class,
                () -> auth.issuePasswordReset("customer", customer));
        String token = auth.issuePasswordReset("customer", admin);
        assertThrows(com.example.bank.exception.ValidationException.class,
                () -> auth.resetPassword("customer", "wrong-token", "CustomerChanged!2026".toCharArray()));
        auth.resetPassword("CUSTOMER", token, "CustomerChanged!2026".toCharArray());
        assertThrows(AuthorizationException.class,
                () -> auth.login("customer", "CustomerPass!2026".toCharArray()));
        assertEquals("customer", auth.login("customer", "CustomerChanged!2026".toCharArray()).username());
        assertThrows(com.example.bank.exception.ValidationException.class,
                () -> auth.resetPassword("customer", token, "CustomerAnother!2026".toCharArray()));
        try (Connection connection = database.connection(); var statement = connection.prepareStatement(
                "SELECT event_type FROM security_audit_event WHERE event_type LIKE 'PASSWORD_RESET_%' ORDER BY event_id");
             var rows = statement.executeQuery()) {
            assertTrue(rows.next()); assertEquals("PASSWORD_RESET_ISSUED", rows.getString(1));
            assertTrue(rows.next()); assertEquals("PASSWORD_RESET_COMPLETED", rows.getString(1));
            assertFalse(rows.next());
        } catch (SQLException e) { fail(e); }
    }

    @Test
    void profileDisplayNameIsValidatedPersistedAndAudited() throws Exception {
        assertEquals("customer", auth.displayName(customer));
        auth.updateDisplayName(customer, "  Jamie Customer  ");
        assertEquals("Jamie Customer", auth.displayName(customer));
        assertEquals("Jamie Customer", new AuthService(database).displayName(customer));
        assertThrows(com.example.bank.exception.ValidationException.class,
                () -> auth.updateDisplayName(customer, "  "));
        assertThrows(com.example.bank.exception.ValidationException.class,
                () -> auth.updateDisplayName(customer, "x".repeat(81)));
        try (Connection connection = database.connection();
             var statement = connection.prepareStatement("SELECT event_type FROM security_audit_event WHERE username='customer' AND event_type='PROFILE_UPDATED'");
             var rows = statement.executeQuery()) {
            assertTrue(rows.next());
            assertEquals("PROFILE_UPDATED", rows.getString(1));
            assertFalse(rows.next());
        }
    }

    @Test
    void profileMigrationBackfillsMissingNamesForExistingUsers() throws Exception {
        auth.seedIfMissing("legacyprofile", "LegacyProfile!2026".toCharArray(), Role.CUSTOMER);
        try (Connection connection = database.connection(); var statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM user_profile WHERE username='legacyprofile'");
            statement.executeUpdate("DELETE FROM schema_version WHERE version=5");
        }
        database.initialize();
        assertEquals("legacyprofile", auth.displayName(auth.login("legacyprofile", "LegacyProfile!2026".toCharArray())));
        try (Connection connection = database.connection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM schema_version WHERE version=5")) {
            assertTrue(rows.next());
            assertEquals(1, rows.getInt(1));
        }
    }

    @Test
    void expiredPasswordResetCodeIsRejected() throws Exception {
        String token = auth.issuePasswordReset("customer", admin);
        try (Connection connection = database.connection(); var statement = connection.prepareStatement(
                "UPDATE password_reset_token SET expires_at=? WHERE username='customer'")) {
            statement.setTimestamp(1, java.sql.Timestamp.from(Instant.parse("2020-01-01T00:00:00Z")));
            assertEquals(1, statement.executeUpdate());
        }
        assertThrows(com.example.bank.exception.ValidationException.class,
                () -> auth.resetPassword("customer", token, "CustomerChanged!2026".toCharArray()));
        assertTrue(auth.passwordMatches("customer", "CustomerPass!2026".toCharArray()));
    }

    @Test
    void idempotencyKeyCannotBeReusedForDifferentRequestAndFailureIsNotDuplicated() {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("10.00"), customer);
        banking.deposit(account.accountNumber(), money("2.00"), customer, "fixed-intent-0001");
        assertThrows(IdempotencyConflictException.class,
                () -> banking.deposit(account.accountNumber(), money("3.00"), customer, "fixed-intent-0001"));
        assertEquals(money("12.00"), banking.getAccount(account.accountNumber(), customer).balance());

        assertThrows(InsufficientFundsException.class,
                () -> banking.withdraw(account.accountNumber(), money("50.00"), customer, "failed-intent-0001"));
        assertThrows(IdempotencyConflictException.class,
                () -> banking.withdraw(account.accountNumber(), money("50.00"), customer, "failed-intent-0001"));
        assertEquals(1, banking.statement(account.accountNumber(), null, null, TransactionStatus.FAILED, customer).size());
    }

    @Test
    void fraudRulesCreatePersistentLargeRapidFailureAndWithdrawalAlerts() {
        FraudDetectionService detector = new FraudDetectionService(database, money("50.00"), 3,
                Duration.ofMinutes(1), 2, Duration.ofMinutes(10), 2, Duration.ofMinutes(10));
        BankingService monitored = new BankingService(database, new AccountDao(), detector);
        BankAccount account = openTestAccount(monitored, "customer", AccountType.CURRENT, money("500.00"), customer);

        monitored.deposit(account.accountNumber(), money("100.00"), customer);
        monitored.deposit(account.accountNumber(), money("1.00"), customer);
        assertThrows(InsufficientFundsException.class, () -> monitored.withdraw(account.accountNumber(), money("1000.00"), customer));
        assertThrows(InsufficientFundsException.class, () -> monitored.withdraw(account.accountNumber(), money("1000.00"), customer));
        monitored.withdraw(account.accountNumber(), money("1.00"), customer);
        monitored.withdraw(account.accountNumber(), money("1.00"), customer);

        var codes = monitored.monitoring(admin).fraudAlerts().stream().map(FraudAlert::ruleCode).collect(java.util.stream.Collectors.toSet());
        assertTrue(codes.contains("LARGE_AMOUNT"));
        assertTrue(codes.contains("RAPID_ACTIVITY"));
        assertTrue(codes.contains("REPEATED_FAILURES"));
        assertTrue(codes.contains("WITHDRAWAL_PATTERN"));
    }

    @Test
    void fraudRiskScoreCombinesEnabledRulesAndAdminChangesPersist() throws Exception {
        assertThrows(AuthorizationException.class,
                () -> banking.updateFraudRule("LARGE_AMOUNT", false, 40, customer));
        FraudDetectionService detector = new FraudDetectionService(database, money("50.00"), 1,
                Duration.ofMinutes(1), 20, Duration.ofMinutes(15), 20, Duration.ofMinutes(10));
        BankingService monitored = new BankingService(database, new AccountDao(), detector);
        BankAccount account = openTestAccount(monitored, "customer", AccountType.CURRENT, money("0.00"), customer);

        monitored.deposit(account.accountNumber(), money("100.00"), customer);
        var firstAlerts = monitored.monitoring(admin).fraudAlerts();
        assertEquals(2, firstAlerts.size());
        assertTrue(firstAlerts.stream().allMatch(alert -> alert.riskScore() == 60));
        assertEquals(1, monitored.searchFraudAlerts("LARGE_AMOUNT", FraudAlertStatus.NEW, "CUSTOMER", null, null, admin).size());
        assertThrows(AuthorizationException.class,
                () -> monitored.searchFraudAlerts(null, null, null, null, null, customer));

        FraudRuleConfig disabled = monitored.updateFraudRule("LARGE_AMOUNT", false, 40, admin);
        assertFalse(disabled.enabled());
        assertEquals(false, new BankingService(database).fraudRules(admin).stream()
                .filter(rule -> rule.ruleCode().equals("LARGE_AMOUNT")).findFirst().orElseThrow().enabled());
        assertEquals(2, monitored.fraudAnalytics(admin).totalAlerts());
        assertEquals(2, monitored.fraudAnalytics(admin).openAlerts());
        try (Connection connection = database.connection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM fraud_rule_audit WHERE rule_code='LARGE_AMOUNT'")) {
            assertTrue(rows.next());
            assertEquals(1, rows.getLong(1));
        }

        TransactionRecord nextDeposit = monitored.deposit(account.accountNumber(), money("100.00"), customer);
        var secondAlerts = monitored.monitoring(admin).fraudAlerts().stream()
                .filter(alert -> alert.transactionId().equals(nextDeposit.id())).toList();
        assertEquals(1, secondAlerts.size());
        assertEquals("RAPID_ACTIVITY", secondAlerts.get(0).ruleCode());
        assertEquals(20, secondAlerts.get(0).riskScore());
    }

    @Test
    void fraudAlertReviewIsAdminOnlyAndEveryChangeIsAudited() throws Exception {
        FraudDetectionService detector = new FraudDetectionService(database, money("10.00"), 100,
                Duration.ofMinutes(1), 20, Duration.ofMinutes(15), 20, Duration.ofMinutes(10));
        BankingService monitored = new BankingService(database, new AccountDao(), detector);
        BankAccount account = openTestAccount(monitored, "customer", AccountType.CURRENT, money("0.00"), customer);
        monitored.deposit(account.accountNumber(), money("12.00"), customer);
        FraudAlert alert = monitored.monitoring(admin).fraudAlerts().stream()
                .filter(item -> item.ruleCode().equals("LARGE_AMOUNT")).findFirst().orElseThrow();

        assertThrows(AuthorizationException.class,
                () -> monitored.reviewFraudAlert(alert.id(), FraudAlertStatus.ESCALATED, "unauthorized", customer));
        FraudAlert reviewed = monitored.reviewFraudAlert(alert.id(), FraudAlertStatus.ESCALATED, "Referred for manual review.", admin);
        assertEquals(FraudAlertStatus.ESCALATED, reviewed.reviewStatus());
        assertEquals("admin", reviewed.reviewedBy());
        assertNotNull(reviewed.reviewedAt());
        try (Connection connection = database.connection();
             var statement = connection.prepareStatement("SELECT previous_status,new_status,reviewer_username,notes FROM fraud_alert_review WHERE alert_id=?")) {
            statement.setString(1, alert.id());
            try (var row = statement.executeQuery()) {
                assertTrue(row.next());
                assertEquals("NEW", row.getString("previous_status"));
                assertEquals("ESCALATED", row.getString("new_status"));
                assertEquals("admin", row.getString("reviewer_username"));
                assertEquals("Referred for manual review.", row.getString("notes"));
                assertFalse(row.next());
            }
        }
    }

    @Test
    void sqlBackupRestoresBalancesAndTransactionHistoryToAnEmptyDatabase() throws Exception {
        Path directory = Files.createTempDirectory("banking-backup-test-");
        String base = directory.toAbsolutePath().toString().replace('\\', '/');
        Database source = new Database("jdbc:h2:file:" + base + "/source;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        source.initialize();
        AuthService sourceAuth = new AuthService(source);
        sourceAuth.register("restoreuser", "RestoreUserPass!2026".toCharArray());
        UserPrincipal sourcePrincipal = sourceAuth.login("restoreuser", "RestoreUserPass!2026".toCharArray());
        BankingService sourceBanking = new BankingService(source);
        new com.example.bank.service.PinService(source, null).setPin(sourcePrincipal, "2468".toCharArray(), "2468".toCharArray());
        BankAccount sourceAccount = sourceBanking.createAccount("restoreuser", AccountType.CURRENT, money("100.00"), sourcePrincipal);
        TransactionRecord deposit = sourceBanking.deposit(sourceAccount.accountNumber(), money("25.00"), sourcePrincipal);
        Path backup = directory.resolve("banking-backup.sql");
        source.backup(backup);
        var verification = source.verifyBackup(backup);
        assertTrue(verification.isValid());
        assertEquals(1, verification.accounts());
        assertEquals(2, verification.transactions());
        assertEquals(64, verification.sha256().length());
        Path corruptBackup = directory.resolve("corrupt-backup.sql");
        Files.writeString(corruptBackup, "THIS IS NOT A VALID H2 BACKUP;");
        assertThrows(IllegalStateException.class, () -> source.verifyBackup(corruptBackup));

        Database restored = new Database("jdbc:h2:file:" + base + "/restored;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        restored.restore(backup);
        restored.initialize();
        AuthService restoredAuth = new AuthService(restored);
        UserPrincipal restoredPrincipal = restoredAuth.login("restoreuser", "RestoreUserPass!2026".toCharArray());
        BankingService restoredBanking = new BankingService(restored);
        assertEquals(money("125.00"), restoredBanking.getAccount(sourceAccount.accountNumber(), restoredPrincipal).balance());
        assertTrue(restoredBanking.statement(sourceAccount.accountNumber(), null, null, TransactionStatus.SUCCESS, restoredPrincipal)
                .stream().anyMatch(transaction -> transaction.id().equals(deposit.id())));
        assertThrows(IllegalStateException.class, () -> restored.restore(backup));
    }

    @Test
    void analyticsReflectTransactionsAndOnlyIncludeOwnedAccountsForCustomers() {
        BankAccount own = openTestAccount(banking, "customer", AccountType.CURRENT, money("10.00"), customer);
        banking.deposit(own.accountNumber(), money("25.00"), customer);
        banking.withdraw(own.accountNumber(), money("5.00"), customer);
        auth.register("otheruser", "OtherUserPass!2026".toCharArray());
        UserPrincipal other = auth.login("otheruser", "OtherUserPass!2026".toCharArray());
        openTestAccount(banking, "otheruser", AccountType.CURRENT, money("90.00"), other);

        var customerAnalytics = banking.analytics(30, customer);
        var adminAnalytics = banking.analytics(30, admin);
        assertEquals(1, customerAnalytics.accountMetrics().stream().mapToLong(AccountMetric::accountCount).sum());
        assertEquals(2, adminAnalytics.accountMetrics().stream().mapToLong(AccountMetric::accountCount).sum());
        assertTrue(customerAnalytics.dailyTransactions().stream().anyMatch(row -> row.type() == TransactionType.DEPOSIT && row.successfulAmount().compareTo(money("25.00")) == 0));
        assertTrue(customerAnalytics.dailyTransactions().stream().anyMatch(row -> row.type() == TransactionType.WITHDRAW && row.successfulAmount().compareTo(money("5.00")) == 0));
    }

    @Test
    void pdfStatementsAndReceiptsContainAuthorizedTransactionData() throws Exception {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("20.00"), customer);
        TransactionRecord deposit = banking.deposit(account.accountNumber(), money("7.50"), customer);
        PdfDocumentService pdfs = new PdfDocumentService();
        var snapshot = banking.statementSnapshot(account.accountNumber(), null, null, null, customer);
        byte[] statement = pdfs.statement(customer.username(), account.accountNumber(), null, null, null, snapshot);
        byte[] receipt = pdfs.receipt(banking.findTransaction(deposit.id(), customer));
        assertEquals(money("0.00"), snapshot.accountBalances().get(0).openingBalance());
        assertEquals(money("27.50"), snapshot.accountBalances().get(0).closingBalance());
        assertEquals(money("27.50"), snapshot.runningBalances().get(deposit.id()));
        assertThrows(InsufficientFundsException.class, () -> banking.withdraw(account.accountNumber(), money("100.00"), customer));
        var failedOnly = banking.statementSnapshot(account.accountNumber(), null, null, TransactionStatus.FAILED, customer);
        assertEquals(1, failedOnly.transactions().size());
        assertEquals(money("27.50"), failedOnly.accountBalances().get(0).closingBalance());
        assertEquals(money("27.50"), failedOnly.runningBalances().get(failedOnly.transactions().get(0).id()));

        assertTrue(new String(statement, 0, 4, java.nio.charset.StandardCharsets.US_ASCII).startsWith("%PDF"));
        try (var document = Loader.loadPDF(statement)) {
            String text = new PDFTextStripper().getText(document);
            assertTrue(text.contains(deposit.id()));
            assertTrue(text.contains("Opening: 0.00"));
            assertTrue(text.contains("Closing: 27.50"));
            assertTrue(text.contains("Running balance: 27.50"));
        }
        try (var document = Loader.loadPDF(receipt)) {
            String text = new PDFTextStripper().getText(document);
            assertTrue(text.contains("TRANSACTION RECEIPT"));
            assertTrue(text.contains(deposit.id()));
            assertTrue(text.contains("7.50"));
        }
    }

    @Test
    void csvExportEscapesFieldsAndPreservesExactMoney() {
        TransactionRecord row = new TransactionRecord("csv-id", TransactionType.TRANSFER, 100L, 200L,
                money("1.25"), TransactionStatus.SUCCESS, null, "memo, \"special\"\nline", "customer", Instant.EPOCH);
        String csv = new String(new CsvDocumentService().transactions(List.of(row)), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFFtransaction_id,type,status"));
        assertTrue(csv.contains("1.25"));
        assertTrue(csv.contains("\"memo, \"\"special\""));
        assertTrue(csv.contains("\"\"\nline\""));
        FraudAlert maliciousDescription = new FraudAlert("alert", "transaction", "customer", 100L,
                "LARGE_AMOUNT", "HIGH", "=HYPERLINK(\"https://example.invalid\")", Instant.EPOCH,
                false, FraudAlertStatus.NEW, null, null, 90);
        String fraudCsv = new String(new CsvDocumentService().fraudAlerts(List.of(maliciousDescription)), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(fraudCsv.startsWith("\uFEFFalert_id,transaction_id"));
        assertTrue(fraudCsv.contains("'=HYPERLINK"), "Spreadsheet formula prefixes must be neutralized in exported descriptions.");
    }

    @Test
    void excelExportsAreReadableKeepExactMoneyAndStoreUntrustedValuesAsText() throws Exception {
        TransactionRecord row = new TransactionRecord("xlsx-id", TransactionType.TRANSFER, 100L, 200L,
                money("99999999999999999.99"), TransactionStatus.SUCCESS, null, "Reviewed transfer", "customer", Instant.EPOCH);
        XlsxDocumentService excel = new XlsxDocumentService();
        try (var workbook = WorkbookFactory.create(new ByteArrayInputStream(excel.transactions(List.of(row))))) {
            var sheet = workbook.getSheet("Transactions");
            assertNotNull(sheet);
            assertEquals("Transaction ID", sheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals("99999999999999999.99", sheet.getRow(1).getCell(5).getStringCellValue(),
                    "Excel export must preserve the full decimal string instead of rounding through a binary float.");
            assertEquals(CellType.STRING, sheet.getRow(1).getCell(0).getCellType());
            assertEquals(0, sheet.getPaneInformation().getVerticalSplitPosition());
        }

        FraudAlert maliciousDescription = new FraudAlert("alert", "transaction", "customer", 100L,
                "LARGE_AMOUNT", "HIGH", "=HYPERLINK(\"https://example.invalid\")", Instant.EPOCH,
                false, FraudAlertStatus.NEW, null, null, 90);
        try (var workbook = WorkbookFactory.create(new ByteArrayInputStream(excel.fraudAlerts(List.of(maliciousDescription))))) {
            var description = workbook.getSheet("Fraud Alerts").getRow(1).getCell(11);
            assertEquals(CellType.STRING, description.getCellType(), "Untrusted text must not become an executable spreadsheet formula.");
            assertEquals("=HYPERLINK(\"https://example.invalid\")", description.getStringCellValue());
        }
    }

    @Test
    void liveMonitoringShowsInFlightWorkerAndPersistentTotals() throws Exception {
        BankAccount account = openTestAccount(banking, "customer", AccountType.CURRENT, money("0.00"), customer);
        AccountDao delegate = new AccountDao();
        var reachedLock = new java.util.concurrent.CountDownLatch(1);
        var releaseLock = new java.util.concurrent.CountDownLatch(1);
        com.example.bank.dao.AccountRepository blocking = new com.example.bank.dao.AccountRepository() {
            private volatile boolean block = true;
            @Override public long insert(Connection c, String owner, AccountType type, BigDecimal balance) throws SQLException { return delegate.insert(c, owner, type, balance); }
            @Override public BankAccount find(Connection c, long number, boolean lock) throws SQLException {
                if (lock && block) {
                    block = false;
                    reachedLock.countDown();
                    try { if (!releaseLock.await(5, TimeUnit.SECONDS)) throw new SQLException("test lock wait expired"); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new SQLException("interrupted", e); }
                }
                return delegate.find(c, number, lock);
            }
            @Override public List<BankAccount> list(Connection c, String owner) throws SQLException { return delegate.list(c, owner); }
            @Override public boolean userExists(Connection c, String username) throws SQLException { return delegate.userExists(c, username); }
            @Override public boolean owns(Connection c, Long number, String username) throws SQLException { return delegate.owns(c, number, username); }
            @Override public void updateBalance(Connection c, long number, BigDecimal balance) throws SQLException { delegate.updateBalance(c, number, balance); }
            @Override public void updateStatus(Connection c, long number, AccountStatus status) throws SQLException { delegate.updateStatus(c, number, status); }
            @Override public List<AccountMetric> metrics(Connection c, String owner) throws SQLException { return delegate.metrics(c, owner); }
        };
        BankingService instrumented = new BankingService(database, blocking);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = pool.submit(() -> instrumented.deposit(account.accountNumber(), money("2.00"), customer));
            assertTrue(reachedLock.await(5, TimeUnit.SECONDS));
            var snapshot = instrumented.monitoring(admin);
            assertEquals(1, snapshot.activeCount());
            assertEquals(1, snapshot.activeThreads().size());
            assertEquals("PROCESSING", snapshot.activeOperations().get(0).status());
            assertEquals(1, snapshot.performance().maximumConcurrentTransactions());
            releaseLock.countDown();
            assertEquals(TransactionStatus.SUCCESS, pending.get(5, TimeUnit.SECONDS).status());
            MonitoringSnapshot completed = instrumented.monitoring(admin);
            assertEquals(2, completed.statusCounts().get(TransactionStatus.SUCCESS));
            assertEquals(1, completed.performance().completedTransactions());
            assertEquals(1, completed.performance().successfulTransactions());
            assertTrue(completed.performance().averageExecutionMillis() > 0);
            assertTrue(completed.performance().averageDatabaseMillis() > 0);
            assertTrue(completed.performance().accountLockAcquisitions() > 0);
            assertTrue(completed.performance().averageAccountLockMillis() > 0);
            assertTrue(completed.performance().transactionsPerSecond() > 0);
        } finally {
            releaseLock.countDown();
            pool.shutdownNow();
        }
    }

    private List<TransactionRecord> parallel(int count, Callable<TransactionRecord> task) throws Exception {
        var pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<TransactionRecord>> tasks = new ArrayList<>();
            for (int i = 0; i < count; i++) tasks.add(task);
            return pool.invokeAll(tasks).stream().map(future -> {
                try { return future.get(10, TimeUnit.SECONDS); }
                catch (Exception e) { throw new java.util.concurrent.CompletionException(e); }
            }).toList();
        } finally { pool.shutdownNow(); }
    }

    private void assertSingleTransaction(List<TransactionRecord> records) {
        assertEquals(1, records.stream().map(TransactionRecord::id).distinct().count());
        assertTrue(records.stream().allMatch(row -> row.status() == TransactionStatus.SUCCESS));
    }

    private BigDecimal money(String value) { return new BigDecimal(value); }
}
