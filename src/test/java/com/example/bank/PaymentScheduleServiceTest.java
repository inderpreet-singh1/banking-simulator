package com.example.bank;

import com.example.bank.db.Database;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.AccountType;
import com.example.bank.model.Role;
import com.example.bank.service.AuthService;
import com.example.bank.service.BankingService;
import com.example.bank.service.PaymentScheduleService;
import com.example.bank.service.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PaymentScheduleServiceTest {
    private Database database;
    private BankingContext context;
    private UserPrincipal alice;
    private UserPrincipal bob;
    private long source;
    private long destination;
    private long beneficiaryId;

    @BeforeEach void setUp() {
        database = new Database("jdbc:h2:mem:schedule_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        database.initialize();
        AuthService auth = new AuthService(database);
        context = new BankingContext(database, auth, new BankingService(database));
        auth.register("alice", "AlicePass!2026".toCharArray());
        auth.register("bob", "BobPass!2026!!".toCharArray());
        alice = auth.login("alice", "AlicePass!2026".toCharArray());
        bob = auth.login("bob", "BobPass!2026!!".toCharArray());
        context.pins().setPin(alice, "2468".toCharArray(), "2468".toCharArray());
        context.pins().setPin(bob, "1357".toCharArray(), "1357".toCharArray());
        source = context.banking().createAccount("alice", AccountType.CURRENT, new BigDecimal("5000.00"), alice).accountNumber();
        destination = context.banking().createAccount("bob", AccountType.CURRENT, BigDecimal.ZERO, bob).accountNumber();
        beneficiaryId = context.beneficiaries().add(destination, "Bob", alice).id();
    }

    @AfterEach void tearDown() { context.stopBackgroundJobs(); database.close(); }

    @Test void scheduleRunsExactlyOnceAndSurvivesServiceRestart() throws Exception {
        var created = schedule("ONCE", new BigDecimal("750.00"), null, null);
        assertEquals(new BigDecimal("5000.00"), context.banking().getAccount(source, alice).balance());
        setDueNow(created.id());

        assertEquals(1, context.paymentSchedules().runDue());
        assertEquals(new BigDecimal("4250.00"), context.banking().getAccount(source, alice).balance());
        assertEquals(new BigDecimal("750.00"), context.banking().getAccount(destination, bob).balance());
        assertEquals("COMPLETED", context.paymentSchedules().find(created.id(), alice).status());
        assertEquals(1, context.paymentSchedules().history(created.id(), alice).size());

        PaymentScheduleService restarted = new PaymentScheduleService(database, context.banking(), context.pins(), context.notifications());
        assertEquals(0, restarted.runDue());
        assertEquals(new BigDecimal("750.00"), context.banking().getAccount(destination, bob).balance());
    }

    @Test void recurringSchedulePauseResumeCancelAndFailedRunArePersisted() throws Exception {
        var recurring = schedule("WEEKLY", new BigDecimal("600.00"), 3, null);
        context.paymentSchedules().pause(recurring.id(), alice);
        assertEquals("PAUSED", context.paymentSchedules().find(recurring.id(), alice).status());
        context.paymentSchedules().resume(recurring.id(), alice);
        setDueNow(recurring.id());
        assertEquals(1, context.paymentSchedules().runDue());
        assertEquals(1, context.paymentSchedules().find(recurring.id(), alice).executionCount());
        assertEquals(1, context.paymentSchedules().history(recurring.id(), alice).size());
        context.paymentSchedules().cancel(recurring.id(), alice);
        assertEquals("CANCELLED", context.paymentSchedules().find(recurring.id(), alice).status());

        var failed = schedule("ONCE", new BigDecimal("9000.00"), null, null);
        setDueNow(failed.id());
        assertEquals(0, context.paymentSchedules().runDue());
        assertEquals("FAILED", context.paymentSchedules().find(failed.id(), alice).status());
        assertEquals("FAILED", context.paymentSchedules().history(failed.id(), alice).get(0).status());
        assertEquals(new BigDecimal("4400.00"), context.banking().getAccount(source, alice).balance());
    }

    @Test void beneficiaryFavoriteActivationAndTransferLimitAreEnforcedAtomically() {
        context.beneficiaries().setFavorite(beneficiaryId, true, alice);
        assertTrue(context.beneficiaries().list(alice, null).get(0).favorite());
        context.beneficiaries().setDailyLimit(beneficiaryId, new BigDecimal("500.00"), alice);
        assertThrows(ValidationException.class, () -> context.banking().transferWithPin(source, destination,
                new BigDecimal("600.00"), "limit test", "2468".toCharArray(), context.pins(), alice, "benef-limit-0001"));
        assertEquals(new BigDecimal("5000.00"), context.banking().getAccount(source, alice).balance());
        assertEquals(BigDecimal.ZERO.setScale(2), context.banking().getAccount(destination, bob).balance());
        context.beneficiaries().setActive(beneficiaryId, false, alice);
        assertThrows(ValidationException.class, () -> schedule("ONCE", new BigDecimal("100.00"), null, null));
    }

    @Test void billRecordFailureRollsBackTheAccountDebit() throws Exception {
        try (Connection connection = database.connection(); Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE bill_payment ADD CONSTRAINT test_reject_bill CHECK (amount < 0)");
        }
        var provider = context.billPay().listProviders(false).get(0);
        assertThrows(RuntimeException.class, () -> context.billPay().payBill(source, provider.id(), "consumer-1",
                new BigDecimal("250.00"), "2468".toCharArray(), false, null, alice, "bill-fail-000001"));
        assertEquals(new BigDecimal("5000.00"), context.banking().getAccount(source, alice).balance());
        context.auth().seedIfMissing("admin", "AdminPass!2026".toCharArray(), Role.ADMIN);
        assertTrue(context.banking().reconcile(context.auth().login("admin", "AdminPass!2026".toCharArray())).isBalanced());
    }

    private PaymentScheduleService.Schedule schedule(String frequency, BigDecimal amount, Integer count, LocalDate end) {
        return context.paymentSchedules().create(source, beneficiaryId, amount, "test payment", frequency,
                LocalDate.now().plusDays(2), end, count, "2468".toCharArray(), alice);
    }

    private void setDueNow(String id) throws Exception {
        try (Connection connection = database.connection(); PreparedStatement stmt = connection.prepareStatement(
                "UPDATE scheduled_transfer SET next_run_date=CURRENT_DATE WHERE schedule_id=?")) {
            stmt.setString(1, id);
            assertEquals(1, stmt.executeUpdate());
        }
    }
}
