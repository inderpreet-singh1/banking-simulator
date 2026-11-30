package com.example.bank;

import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.*;
import com.example.bank.service.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BankingExpansionTest {
    private Database database;
    private BankingContext ctx;
    private UserPrincipal admin;
    private UserPrincipal alice;
    private UserPrincipal bob;

    @BeforeEach
    void setUp() {
        database = new Database("jdbc:h2:mem:expansion_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        database.initialize();
        AuthService auth = new AuthService(database);
        BankingService banking = new BankingService(database);
        ctx = new BankingContext(database, auth, banking);

        auth.seedIfMissing("admin", "AdminPass!2026".toCharArray(), Role.ADMIN);
        auth.register("alice", "AlicePass!2026".toCharArray());
        auth.register("bob", "BobPass!2026!!".toCharArray());

        admin = auth.login("admin", "AdminPass!2026".toCharArray());
        alice = auth.login("alice", "AlicePass!2026".toCharArray());
        bob = auth.login("bob", "BobPass!2026!!".toCharArray());
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private BankAccount openTestAccount(String owner, AccountType type, BigDecimal opening, UserPrincipal actor) {
        if (actor.role() == Role.CUSTOMER && !ctx.pins().hasPin(actor))
            ctx.pins().setPin(actor, "2468".toCharArray(), "2468".toCharArray());
        return ctx.banking().createAccount(owner, type, opening, actor);
    }

    @Test
    void transactionPinCreationVerificationLockoutAndReset() {
        assertFalse(ctx.pins().hasPin(alice));
        assertThrows(ValidationException.class, () ->
                ctx.pins().setPin(alice, "12a4".toCharArray(), "12a4".toCharArray()));
        assertThrows(ValidationException.class, () ->
                ctx.pins().setPin(alice, "1234".toCharArray(), "5678".toCharArray()));

        ctx.pins().setPin(alice, "2580".toCharArray(), "2580".toCharArray());
        assertTrue(ctx.pins().hasPin(alice));
        ctx.pins().verifyPin(alice, "2580".toCharArray());

        for (int i = 0; i < PinService.MAX_PIN_FAILURES; i++) {
            assertThrows(AuthorizationException.class, () -> ctx.pins().verifyPin(alice, "0000".toCharArray()));
        }
        assertTrue(ctx.pins().status(alice).isLocked(java.time.Instant.now().plusSeconds(5)));
        assertThrows(AuthorizationException.class, () -> ctx.pins().verifyPin(alice, "2580".toCharArray()));

        ctx.pins().resetPinWithPassword(alice, ctx.auth(), "AlicePass!2026".toCharArray(),
                "135790".toCharArray(), "135790".toCharArray());
        ctx.pins().verifyPin(alice, "135790".toCharArray());
    }

    @Test
    void customerCannotOpenFirstAccountWithoutPinAndExistingPinIsReused() {
        assertFalse(ctx.pins().hasPin(alice));
        assertThrows(ValidationException.class, () -> ctx.banking().createAccount(
                "alice", AccountType.CURRENT, BigDecimal.ZERO, alice));
        assertFalse(ctx.pins().hasPin(alice));

        var first = ctx.banking().createAccountWithPin("alice", AccountType.SAVINGS, new BigDecimal("500.00"),
                "1122".toCharArray(), "1122".toCharArray(), ctx.pins(), alice);
        var second = ctx.banking().createAccount("alice", AccountType.CURRENT, BigDecimal.ZERO, alice);
        assertTrue(ctx.pins().hasPin(alice));
        assertEquals(AccountType.SAVINGS, first.type());
        assertEquals(AccountType.CURRENT, second.type());
    }

    @Test
    void pinVerifiedTransferAndAccountClosure() {
        BankAccount aliceAcc = ctx.banking().createAccountWithPin("alice", AccountType.SAVINGS,
                new BigDecimal("5000.00"), "4321".toCharArray(), "4321".toCharArray(), ctx.pins(), alice);
        BankAccount bobAcc = openTestAccount("bob", AccountType.CURRENT, BigDecimal.ZERO, bob);

        assertThrows(AuthorizationException.class, () ->
                ctx.banking().transferWithPin(aliceAcc.accountNumber(), bobAcc.accountNumber(),
                        new BigDecimal("500.00"), "Wrong PIN", "9999".toCharArray(), ctx.pins(), alice, null));
        assertEquals(new BigDecimal("5000.00"), ctx.banking().getAccount(aliceAcc.accountNumber(), alice).balance());

        TransactionRecord tx = ctx.banking().transferWithPin(aliceAcc.accountNumber(), bobAcc.accountNumber(),
                new BigDecimal("1200.00"), "Rent payment", "4321".toCharArray(), ctx.pins(), alice, null);
        assertEquals(TransactionStatus.SUCCESS, tx.status());
        assertEquals(new BigDecimal("3800.00"), ctx.banking().getAccount(aliceAcc.accountNumber(), alice).balance());
        assertEquals(new BigDecimal("1200.00"), ctx.banking().getAccount(bobAcc.accountNumber(), bob).balance());

        // Account closure requires zero balance
        assertThrows(ValidationException.class, () -> ctx.banking().closeAccount(bobAcc.accountNumber(), bob));
        ctx.banking().withdraw(bobAcc.accountNumber(), new BigDecimal("1200.00"), "Empty before close", bob, null);
        ctx.banking().closeAccount(bobAcc.accountNumber(), bob);
        assertEquals(AccountStatus.CLOSED, ctx.banking().getAccount(bobAcc.accountNumber(), bob).status());
        assertTrue(ctx.banking().reconcile(admin).isBalanced());
    }

    @Test
    void beneficiariesAndAdvancedTransactionSearch() {
        BankAccount aliceAcc = ctx.banking().createAccountWithPin("alice", AccountType.CURRENT, new BigDecimal("10000.00"),
                "1122".toCharArray(), "1122".toCharArray(), ctx.pins(), alice);
        BankAccount bobAcc = openTestAccount("bob", AccountType.CURRENT, BigDecimal.ZERO, bob);

        Beneficiary saved = ctx.beneficiaries().add(bobAcc.accountNumber(), "Bob Office", alice);
        assertEquals("bob", saved.recipientName());
        assertThrows(ValidationException.class, () -> ctx.beneficiaries().add(bobAcc.accountNumber(), "Dup", alice));
        assertEquals(1, ctx.beneficiaries().list(alice, "Office").size());
        ctx.beneficiaries().updateNickname(saved.id(), "Bob Studio", alice);
        assertEquals("Bob Studio", ctx.beneficiaries().list(alice, "Studio").get(0).nickname());

        ctx.banking().transferWithPin(aliceAcc.accountNumber(), bobAcc.accountNumber(),
                new BigDecimal("750.00"), "Design Invoice", "1122".toCharArray(), ctx.pins(), alice, null);

        var search = ctx.banking().searchTransactions(new TransactionSearchCriteria(
                null, aliceAcc.accountNumber(), "Invoice", null,
                new BigDecimal("500.00"), new BigDecimal("1000.00"),
                null, null, TransactionType.TRANSFER, TransactionStatus.SUCCESS,
                TransactionSearchCriteria.SortOrder.HIGHEST_AMOUNT, 0, 25), alice);
        assertEquals(1, search.totalRecords());
        assertEquals(new BigDecimal("750.00"), search.transactions().get(0).amount());

        ctx.beneficiaries().delete(saved.id(), alice);
        assertTrue(ctx.beneficiaries().list(alice, null).isEmpty());
    }

    @Test
    void fdRdCreditCardLoanAndInsuranceWorkflows() {
        BankAccount aliceAcc = ctx.banking().createAccountWithPin("alice", AccountType.CURRENT,
                new BigDecimal("50000.00"), "5566".toCharArray(), "5566".toCharArray(), ctx.pins(), alice);

        // FD open and premature close
        var fd = ctx.deposits().openFd(aliceAcc.accountNumber(), new BigDecimal("10000.00"), 12, "5566".toCharArray(), alice, null);
        assertEquals("ACTIVE", fd.status());
        assertTrue(fd.maturityAmount().compareTo(new BigDecimal("10000.00")) > 0);
        var closedFd = ctx.deposits().prematureCloseFd(fd.id(), alice);
        assertEquals("CLOSED_PREMATURE", closedFd.status());

        // RD open and installment
        var rd = ctx.deposits().openRd(aliceAcc.accountNumber(), new BigDecimal("2000.00"), 6, "5566".toCharArray(), alice);
        var rd2 = ctx.deposits().payRdInstallment(rd.id(), alice);
        assertEquals(2, rd2.paidInstallments());
        ctx.deposits().closeRd(rd.id(), alice);

        // Credit Card: apply -> customer cannot approve -> admin approves -> spend -> pay bill
        var card = ctx.creditCards().apply("GOLD", new BigDecimal("100000.00"), alice);
        assertEquals("PENDING", card.status());
        assertThrows(AuthorizationException.class, () -> ctx.creditCards().reviewApplication(card.id(), true, alice));
        var activeCard = ctx.creditCards().reviewApplication(card.id(), true, admin);
        assertEquals("ACTIVE", activeCard.status());
        var afterSpend = ctx.creditCards().spend(card.id(), "Electronics Store", "ELECTRONICS", new BigDecimal("1500.00"), alice);
        assertEquals(new BigDecimal("1500.00"), afterSpend.outstandingBalance());
        var afterPay = ctx.creditCards().payBill(card.id(), aliceAcc.accountNumber(), new BigDecimal("1500.00"), "5566".toCharArray(), alice, null);
        assertEquals(new BigDecimal("0.00"), afterPay.outstandingBalance());

        // Loan: apply -> admin approve & disburse -> pay EMI
        var loan = ctx.loans().apply(aliceAcc.accountNumber(), "PERSONAL", new BigDecimal("24000.00"), 12, alice);
        assertEquals("PENDING", loan.status());
        assertTrue(loan.emiAmount().compareTo(new BigDecimal("2000.00")) > 0);
        var approvedLoan = ctx.loans().review(loan.id(), true, "Verified", admin);
        assertEquals("APPROVED", approvedLoan.status());
        var afterEmi = ctx.loans().payInstallment(loan.id(), approvedLoan.emiAmount(), "5566".toCharArray(), alice, null);
        assertTrue(afterEmi.outstandingBalance().compareTo(new BigDecimal("24000.00")) < 0);

        // Insurance
        var policy = ctx.insurance().purchasePolicy(aliceAcc.accountNumber(), "HEALTH", "Health Shield",
                new BigDecimal("500000.00"), 30, "5566".toCharArray(), alice);
        assertEquals("ACTIVE", policy.status());
        assertTrue(ctx.banking().reconcile(admin).isBalanced());
    }

    @Test
    void billPayDebitForexUpiMutualFundsAndTaxSummary() {
        BankAccount aliceAcc = ctx.banking().createAccountWithPin("alice", AccountType.CURRENT,
                new BigDecimal("40000.00"), "7788".toCharArray(), "7788".toCharArray(), ctx.pins(), alice);
        BankAccount bobAcc = ctx.banking().createAccountWithPin("bob", AccountType.CURRENT, BigDecimal.ZERO,
                "8899".toCharArray(), "8899".toCharArray(), ctx.pins(), bob);

        // Bill Pay
        var bill = ctx.billPay().payBill(aliceAcc.accountNumber(), "ELEC_PSPCL", "CONS-901",
                new BigDecimal("850.00"), "7788".toCharArray(), true, "Home Power", alice, null);
        assertEquals(new BigDecimal("850.00"), bill.amount());
        assertEquals(1, ctx.billPay().listSavedBillers(alice).size());

        // Debit Card & Forex
        var dcard = ctx.debitForex().issueOrGetCard(aliceAcc.accountNumber(), alice);
        var updatedCard = ctx.debitForex().updateCardControls(dcard.id(), "ACTIVE", new BigDecimal("25000.00"), true, true, alice);
        assertTrue(updatedCard.internationalEnabled());
        var fx = ctx.debitForex().executeForex(aliceAcc.accountNumber(), "USD", new BigDecimal("10.00"), "BUY_FOREX", "7788".toCharArray(), alice);
        assertEquals("USD", fx.currencyCode());

        // UPI Simulator
        var aliceUpi = ctx.upi().createProfile("alice", aliceAcc.accountNumber(), alice);
        var bobUpi = ctx.upi().createProfile("bob", bobAcc.accountNumber(), bob);
        var upiPay = ctx.upi().sendMoney(aliceUpi.upiId(), bobUpi.upiId(), new BigDecimal("500.00"), "Lunch", "7788".toCharArray(), alice, null);
        assertEquals("SUCCESS", upiPay.status());
        var req = ctx.upi().requestMoney(aliceUpi.upiId(), bobUpi.upiId(), new BigDecimal("100.00"), "Split", alice);
        var paidReq = ctx.upi().respondCollectRequest(req.id(), true, "8899".toCharArray(), bob);
        assertEquals("SUCCESS", paidReq.status());
        assertTrue(ctx.upi().qrPayload(aliceUpi.upiId()).contains("mode=SIMULATOR"));
        BigDecimal bobBalanceBeforeDecline = ctx.banking().getAccount(bobAcc.accountNumber(), bob).balance();
        var declineReq = ctx.upi().requestMoney(aliceUpi.upiId(), bobUpi.upiId(), new BigDecimal("10.00"), "Decline test", alice);
        assertEquals("DECLINED", ctx.upi().respondCollectRequest(declineReq.id(), false, null, bob).status());
        assertEquals(bobBalanceBeforeDecline, ctx.banking().getAccount(bobAcc.accountNumber(), bob).balance());

        // Mutual Funds & SIP
        var holding = ctx.mutualFunds().buyUnits(aliceAcc.accountNumber(), "MF_EQ_BLUECHIP", new BigDecimal("2000.00"), "7788".toCharArray(), alice);
        assertTrue(holding.units().compareTo(BigDecimal.ZERO) > 0);
        ctx.mutualFunds().startSip(aliceAcc.accountNumber(), "MF_DEBT_BOND", new BigDecimal("1000.00"), 12, "7788".toCharArray(), alice);
        assertEquals(1, ctx.mutualFunds().listSips(alice).size());

        // Tax estimate & Notifications
        var tax = ctx.taxReports().annualEstimate(2026, alice);
        assertNotNull(tax);
        assertFalse(ctx.notifications().list(alice, false, 20).isEmpty());
        assertTrue(ctx.banking().reconcile(admin).isBalanced());
    }

    @Test
    void concurrentPinVerifiedTransfersAndLedgerReconciliation() throws Exception {
        BankAccount a1 = ctx.banking().createAccountWithPin("alice", AccountType.CURRENT,
                new BigDecimal("50000.00"), "2468".toCharArray(), "2468".toCharArray(), ctx.pins(), alice);
        BankAccount b1 = ctx.banking().createAccountWithPin("bob", AccountType.CURRENT,
                new BigDecimal("50000.00"), "1357".toCharArray(), "1357".toCharArray(), ctx.pins(), bob);

        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        var latch = new java.util.concurrent.CountDownLatch(20);
        for (int i = 0; i < 10; i++) {
            pool.submit(() -> {
                try {
                    ctx.banking().transferWithPin(a1.accountNumber(), b1.accountNumber(),
                            new BigDecimal("100.00"), "Concurrent A->B", "2468".toCharArray(), ctx.pins(), alice, null);
                } finally { latch.countDown(); }
            });
            pool.submit(() -> {
                try {
                    ctx.banking().transferWithPin(b1.accountNumber(), a1.accountNumber(),
                            new BigDecimal("100.00"), "Concurrent B->A", "1357".toCharArray(), ctx.pins(), bob, null);
                } finally { latch.countDown(); }
            });
        }
        assertTrue(latch.await(30, java.util.concurrent.TimeUnit.SECONDS));
        pool.shutdown();
        assertEquals(new BigDecimal("50000.00"), ctx.banking().getAccount(a1.accountNumber(), alice).balance());
        assertEquals(new BigDecimal("50000.00"), ctx.banking().getAccount(b1.accountNumber(), bob).balance());
        assertTrue(ctx.banking().reconcile(admin).isBalanced());
    }

    @Test
    void unauthorizedCrossCustomerAccessIsRejectedAcrossAllModules() {
        BankAccount aliceAcc = ctx.banking().createAccountWithPin("alice", AccountType.CURRENT,
                new BigDecimal("25000.00"), "3141".toCharArray(), "3141".toCharArray(), ctx.pins(), alice);
        var fd = ctx.deposits().openFd(aliceAcc.accountNumber(), new BigDecimal("5000.00"), 12, "3141".toCharArray(), alice, null);
        var card = ctx.creditCards().apply("CLASSIC", new BigDecimal("25000.00"), alice);
        var loan = ctx.loans().apply(aliceAcc.accountNumber(), "PERSONAL", new BigDecimal("15000.00"), 12, alice);
        var ben = ctx.beneficiaries().add(aliceAcc.accountNumber(), "Self", alice);

        assertThrows(AuthorizationException.class, () -> ctx.deposits().prematureCloseFd(fd.id(), bob));
        assertThrows(AuthorizationException.class, () -> ctx.creditCards().findCard(card.id(), bob));
        assertThrows(AuthorizationException.class, () -> ctx.loans().findLoan(loan.id(), bob));
        assertThrows(ValidationException.class, () -> ctx.beneficiaries().delete(ben.id(), bob));
        assertThrows(AuthorizationException.class, () -> ctx.auth().listCustomers(alice, null));
        assertThrows(AuthorizationException.class, () -> ctx.taxReports().listSettings(alice));
    }

    @Test
    void legacyMigrationAllowsAccountClosureAndSearchPaginationScale() {
        BankAccount acct = openTestAccount("alice", AccountType.CURRENT, new BigDecimal("500.00"), alice);
        for (int i = 0; i < 60; i++) {
            ctx.banking().deposit(acct.accountNumber(), new BigDecimal("10.00"), "Batch #" + i, alice, null);
        }
        var page1 = ctx.banking().searchTransactions(new TransactionSearchCriteria(
                null, acct.accountNumber(), "Batch", null, null, null,
                null, null, TransactionType.DEPOSIT, TransactionStatus.SUCCESS,
                TransactionSearchCriteria.SortOrder.NEWEST, 0, 25), alice);
        assertEquals(60, page1.totalRecords());
        assertEquals(3, page1.totalPages());
        assertEquals(25, page1.transactions().size());

        ctx.banking().withdraw(acct.accountNumber(), new BigDecimal("1100.00"), "Drain", alice, null);
        ctx.banking().closeAccount(acct.accountNumber(), alice);
        assertEquals(AccountStatus.CLOSED, ctx.banking().getAccount(acct.accountNumber(), alice).status());
    }

    @Test
    void legacyV1SchemaMigratesCleanlyAndAllowsAccountClosure() throws Exception {
        String url = "jdbc:h2:mem:legacy_mig_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000";
        try (Database legacyDb = new Database(url, "sa", "")) {
            try (var conn = legacyDb.connection(); var st = conn.createStatement()) {
                st.execute("CREATE TABLE app_user (username VARCHAR(64) PRIMARY KEY, password_hash VARCHAR(512) NOT NULL, role VARCHAR(16) NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
                st.execute("CREATE TABLE bank_account (account_no BIGINT GENERATED BY DEFAULT AS IDENTITY (START WITH 1000000000) PRIMARY KEY, owner_username VARCHAR(64) NOT NULL REFERENCES app_user(username), account_type VARCHAR(16) NOT NULL, balance DECIMAL(19,2) NOT NULL CHECK (balance >= 0), status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','INACTIVE','FROZEN')), created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
            }
            legacyDb.initialize();
            AuthService legacyAuth = new AuthService(legacyDb);
            BankingContext legacyCtx = new BankingContext(legacyDb, legacyAuth, new BankingService(legacyDb));
            legacyAuth.register("legacyuser", "LegacyPass!2026".toCharArray());
            UserPrincipal lp = legacyAuth.login("legacyuser", "LegacyPass!2026".toCharArray());
            BankAccount acc = legacyCtx.banking().createAccountWithPin("legacyuser", AccountType.CURRENT, BigDecimal.ZERO,
                    "2468".toCharArray(), "2468".toCharArray(), legacyCtx.pins(), lp);
            legacyCtx.banking().closeAccount(acc.accountNumber(), lp);
            assertEquals(AccountStatus.CLOSED, legacyCtx.banking().getAccount(acc.accountNumber(), lp).status());
        }
    }

    @Test
    void concurrentPinVerificationLockoutAndUnauthorizedTransferRejection() throws Exception {
        assertThrows(ValidationException.class, () -> ctx.banking().createAccount(
                "alice", AccountType.CURRENT, new BigDecimal("5000.00"), alice));
        BankAccount a1 = ctx.banking().createAccountWithPin("alice", AccountType.CURRENT, new BigDecimal("5000.00"),
                "9090".toCharArray(), "9090".toCharArray(), ctx.pins(), alice);
        BankAccount b1 = openTestAccount("bob", AccountType.CURRENT, BigDecimal.ZERO, bob);

        // A blank PIN must fail even after the account has been configured.
        assertThrows(ValidationException.class, () ->
                ctx.banking().transferWithPin(a1.accountNumber(), b1.accountNumber(),
                        new BigDecimal("100.00"), "No PIN", new char[0], ctx.pins(), alice, null));
        assertEquals(new BigDecimal("5000.00"), ctx.banking().getAccount(a1.accountNumber(), alice).balance());

        var pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        var latch = new java.util.concurrent.CountDownLatch(6);
        for (int i = 0; i < 6; i++) {
            pool.submit(() -> {
                try { ctx.pins().verifyPin(alice, "0000".toCharArray()); }
                catch (AuthorizationException ignored) { }
                finally { latch.countDown(); }
            });
        }
        assertTrue(latch.await(15, java.util.concurrent.TimeUnit.SECONDS));
        pool.shutdown();
        assertTrue(ctx.pins().status(alice).isLocked(java.time.Instant.now().plusSeconds(5)));
    }

    @Test
    void concurrentFdPrematureClosurePaysOutOnlyOnce() throws Exception {
        BankAccount acc = ctx.banking().createAccountWithPin("alice", AccountType.CURRENT,
                new BigDecimal("20000.00"), "5150".toCharArray(), "5150".toCharArray(), ctx.pins(), alice);
        var fd = ctx.deposits().openFd(acc.accountNumber(), new BigDecimal("10000.00"), 12, "5150".toCharArray(), alice, null);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        var latch = new java.util.concurrent.CountDownLatch(4);
        var successes = new java.util.concurrent.atomic.AtomicInteger();
        for (int i = 0; i < 4; i++) {
            pool.submit(() -> {
                try {
                    ctx.deposits().prematureCloseFd(fd.id(), alice);
                    successes.incrementAndGet();
                } catch (ValidationException ignored) { }
                finally { latch.countDown(); }
            });
        }
        assertTrue(latch.await(15, java.util.concurrent.TimeUnit.SECONDS));
        pool.shutdown();
        assertEquals(1, successes.get(), "FD premature closure must succeed exactly once.");
        assertTrue(ctx.banking().reconcile(admin).isBalanced());
    }

    @Test
    void fixedAndRecurringDepositOperationsRollBackWithAccountLedger() throws Exception {
        BankAccount fdAccount = ctx.banking().createAccountWithPin("alice", AccountType.CURRENT,
                new BigDecimal("20000.00"), "5150".toCharArray(), "5150".toCharArray(), ctx.pins(), alice);
        BigDecimal fdBeforeOpen = ctx.banking().getAccount(fdAccount.accountNumber(), alice).balance();
        try (var connection = database.connection(); var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE fixed_deposit ADD CONSTRAINT reject_fd_open CHECK (principal_amount < 10000)");
        }
        assertThrows(BankException.class, () -> ctx.deposits().openFd(fdAccount.accountNumber(),
                new BigDecimal("10000.00"), 12, "5150".toCharArray(), alice, null));
        assertEquals(fdBeforeOpen, ctx.banking().getAccount(fdAccount.accountNumber(), alice).balance());
        try (var connection = database.connection(); var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE fixed_deposit DROP CONSTRAINT reject_fd_open");
        }
        var fd = ctx.deposits().openFd(fdAccount.accountNumber(), new BigDecimal("10000.00"),
                12, "5150".toCharArray(), alice, "fd-open-key-01");
        var replayedFd = ctx.deposits().openFd(fdAccount.accountNumber(), new BigDecimal("10000.00"),
                12, "5150".toCharArray(), alice, "fd-open-key-01");
        assertEquals(fd.id(), replayedFd.id());
        BigDecimal fdAfterOpen = ctx.banking().getAccount(fdAccount.accountNumber(), alice).balance();
        try (var connection = database.connection(); var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE fixed_deposit ADD CONSTRAINT reject_fd_close CHECK (status <> 'CLOSED_PREMATURE')");
        }
        assertThrows(BankException.class, () -> ctx.deposits().prematureCloseFd(fd.id(), alice));
        assertEquals("ACTIVE", ctx.deposits().findFd(fd.id(), alice).status());
        assertEquals(fdAfterOpen, ctx.banking().getAccount(fdAccount.accountNumber(), alice).balance());
        try (var connection = database.connection(); var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE fixed_deposit DROP CONSTRAINT reject_fd_close");
        }
        ctx.deposits().prematureCloseFd(fd.id(), alice);

        BankAccount rdAccount = ctx.banking().createAccount("alice", AccountType.SAVINGS, new BigDecimal("2000.00"), alice);
        var rd = ctx.deposits().openRd(rdAccount.accountNumber(), new BigDecimal("1000.00"), 6,
                "5150".toCharArray(), alice, "rd-open-key-01");
        var replayedRd = ctx.deposits().openRd(rdAccount.accountNumber(), new BigDecimal("1000.00"), 6,
                "5150".toCharArray(), alice, "rd-open-key-01");
        assertEquals(rd.id(), replayedRd.id());
        BigDecimal rdAfterOpen = ctx.banking().getAccount(rdAccount.accountNumber(), alice).balance();
        try (var connection = database.connection(); var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE recurring_deposit ADD CONSTRAINT reject_rd_close CHECK (status <> 'CLOSED')");
        }
        assertThrows(BankException.class, () -> ctx.deposits().closeRd(rd.id(), alice));
        assertEquals("ACTIVE", ctx.deposits().findRd(rd.id(), alice).status());
        assertEquals(rdAfterOpen, ctx.banking().getAccount(rdAccount.accountNumber(), alice).balance());
        try (var connection = database.connection(); var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE recurring_deposit DROP CONSTRAINT reject_rd_close");
        }
        ctx.deposits().closeRd(rd.id(), alice);
        assertEquals("CLOSED", ctx.deposits().findRd(rd.id(), alice).status());
        assertTrue(ctx.banking().reconcile(admin).isBalanced());
    }

    @Test
    void upiCollectApprovalAndTransferRollBackTogetherAndRejectDuplicateApproval() throws Exception {
        BankAccount payerAccount = ctx.banking().createAccountWithPin("alice", AccountType.CURRENT,
                new BigDecimal("1000.00"), "1010".toCharArray(), "1010".toCharArray(), ctx.pins(), alice);
        BankAccount payeeAccount = ctx.banking().createAccountWithPin("bob", AccountType.CURRENT,
                BigDecimal.ZERO, "2020".toCharArray(), "2020".toCharArray(), ctx.pins(), bob);
        var payer = ctx.upi().createProfile("alice", payerAccount.accountNumber(), alice);
        var payee = ctx.upi().createProfile("bob", payeeAccount.accountNumber(), bob);
        var request = ctx.upi().requestMoney(payee.upiId(), payer.upiId(), new BigDecimal("250.00"), "Shared bill", bob);

        try (var connection = database.connection(); var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE upi_transaction ADD CONSTRAINT reject_upi_success CHECK (status <> 'SUCCESS')");
        }
        assertThrows(BankException.class, () -> ctx.upi().respondCollectRequest(request.id(), true,
                "1010".toCharArray(), alice));
        assertEquals("PENDING", ctx.upi().listTransactions(alice).stream()
                .filter(tx -> tx.id().equals(request.id())).findFirst().orElseThrow().status());
        assertEquals(new BigDecimal("1000.00"), ctx.banking().getAccount(payerAccount.accountNumber(), alice).balance());
        assertEquals(BigDecimal.ZERO.setScale(2), ctx.banking().getAccount(payeeAccount.accountNumber(), bob).balance());
        try (var connection = database.connection(); var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE upi_transaction DROP CONSTRAINT reject_upi_success");
        }

        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        var done = new java.util.concurrent.CountDownLatch(2);
        var successes = new java.util.concurrent.atomic.AtomicInteger();
        for (int i = 0; i < 2; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    ctx.upi().respondCollectRequest(request.id(), true, "1010".toCharArray(), alice);
                    successes.incrementAndGet();
                } catch (ValidationException | AuthorizationException ignored) { }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                finally { done.countDown(); }
            });
        }
        start.countDown();
        assertTrue(done.await(15, java.util.concurrent.TimeUnit.SECONDS));
        pool.shutdown();
        assertEquals(1, successes.get());
        assertEquals("SUCCESS", ctx.upi().listTransactions(alice).stream()
                .filter(tx -> tx.id().equals(request.id())).findFirst().orElseThrow().status());
        assertEquals(new BigDecimal("750.00"), ctx.banking().getAccount(payerAccount.accountNumber(), alice).balance());
        assertEquals(new BigDecimal("250.00"), ctx.banking().getAccount(payeeAccount.accountNumber(), bob).balance());
        assertTrue(ctx.banking().reconcile(admin).isBalanced());
    }
}
