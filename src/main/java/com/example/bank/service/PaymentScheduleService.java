package com.example.bank.service;

import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.BankAccount;
import com.example.bank.model.Role;
import com.example.bank.model.TransactionRecord;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Durable one-off and recurring beneficiary transfers. */
public final class PaymentScheduleService implements AutoCloseable {
    public record Schedule(String id, String owner, long sourceAccount, Long beneficiaryId, long recipientAccount,
                          String recipientName, String nickname, BigDecimal amount, String remarks, String frequency,
                          LocalDate nextRunDate, LocalDate endDate, Integer maxCount, int executionCount,
                          int consecutiveFailures, String status, String lastError, Instant createdAt) { }
    public record Run(long id, String scheduleId, LocalDate scheduledDate, int attempt, String status,
                      String transactionId, String error, Instant createdAt) { }
    private record BeneficiaryTarget(long account, String name, String nickname) { }

    private final Database database;
    private final BankingService banking;
    private final PinService pins;
    private final NotificationService notifications;
    private volatile ScheduledExecutorService worker;

    public PaymentScheduleService(Database database, BankingService banking, PinService pins, NotificationService notifications) {
        this.database = java.util.Objects.requireNonNull(database);
        this.banking = java.util.Objects.requireNonNull(banking);
        this.pins = java.util.Objects.requireNonNull(pins);
        this.notifications = java.util.Objects.requireNonNull(notifications);
    }

    public Schedule create(long source, long beneficiaryId, BigDecimal amount, String remarks,
                           String frequency, LocalDate startDate, LocalDate endDate, Integer maxCount,
                           char[] pin, UserPrincipal actor) {
        requireCustomer(actor);
        pins.verifyPin(actor, pin);
        String cadence = cleanFrequency(frequency);
        LocalDate today = LocalDate.now();
        if (startDate == null || !startDate.isAfter(today)) throw new ValidationException("Choose a future start date.");
        if (endDate != null && endDate.isBefore(startDate)) throw new ValidationException("End date must be on or after the start date.");
        if ("ONCE".equals(cadence) && (endDate != null || maxCount != null))
            throw new ValidationException("A one-time transfer does not need an end date or payment count.");
        if (maxCount != null && (maxCount < 1 || maxCount > 1200)) throw new ValidationException("Payment count must be between 1 and 1200.");
        BigDecimal normalized = normalizeAmount(amount);
        BankAccount account = banking.getAccount(source, actor);
        if (account.status() != com.example.bank.model.AccountStatus.ACTIVE) throw new ValidationException("The source account is not active.");
        String note = remarks == null ? "" : remarks.trim();
        if (note.length() > 120 || note.chars().anyMatch(Character::isISOControl)) throw new ValidationException("Remarks must be at most 120 printable characters.");
        BeneficiaryTarget target = beneficiary(beneficiaryId, actor.username());
        if (target.account() == source) throw new ValidationException("Choose a beneficiary account different from the source account.");
        String id = UUID.randomUUID().toString();
        String status = "ONCE".equals(cadence) ? "SCHEDULED" : "ACTIVE";
        try (Connection connection = database.connection(); PreparedStatement stmt = connection.prepareStatement(
                "INSERT INTO scheduled_transfer(schedule_id,owner_username,source_account,beneficiary_id,recipient_account,recipient_name,beneficiary_nickname,amount,remarks,frequency,next_run_date,end_date,max_count,status) " +
                        "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            stmt.setString(1, id); stmt.setString(2, actor.username()); stmt.setLong(3, source); stmt.setLong(4, beneficiaryId);
            stmt.setLong(5, target.account()); stmt.setString(6, target.name()); stmt.setString(7, target.nickname());
            stmt.setBigDecimal(8, normalized); stmt.setString(9, note.isBlank() ? null : note); stmt.setString(10, cadence);
            stmt.setDate(11, Date.valueOf(startDate)); stmt.setDate(12, endDate == null ? null : Date.valueOf(endDate));
            if (maxCount == null) stmt.setNull(13, java.sql.Types.INTEGER); else stmt.setInt(13, maxCount);
            stmt.setString(14, status); stmt.executeUpdate();
        } catch (SQLException e) { throw new BankException("Could not schedule the transfer.", e); }
        return find(id, actor);
    }

    public Schedule edit(String id, BigDecimal amount, String remarks, LocalDate nextRun, LocalDate endDate,
                         Integer maxCount, char[] pin, UserPrincipal actor) {
        requireCustomer(actor); pins.verifyPin(actor, pin);
        BigDecimal normalized = normalizeAmount(amount);
        String note = remarks == null ? "" : remarks.trim();
        if (note.length() > 120 || note.chars().anyMatch(Character::isISOControl)) throw new ValidationException("Remarks must be at most 120 printable characters.");
        if (nextRun == null || !nextRun.isAfter(LocalDate.now())) throw new ValidationException("Choose a future execution date.");
        if (endDate != null && endDate.isBefore(nextRun)) throw new ValidationException("End date must be on or after the next payment date.");
        if (maxCount != null && (maxCount < 1 || maxCount > 1200)) throw new ValidationException("Payment count must be between 1 and 1200.");
        try (Connection connection = database.connection(); PreparedStatement stmt = connection.prepareStatement(
                "UPDATE scheduled_transfer SET amount=?,remarks=?,next_run_date=?,end_date=?,max_count=?,updated_at=CURRENT_TIMESTAMP " +
                        "WHERE schedule_id=? AND owner_username=? AND execution_count=0 AND status IN ('SCHEDULED','ACTIVE')")) {
            stmt.setBigDecimal(1, normalized); stmt.setString(2, note.isBlank() ? null : note); stmt.setDate(3, Date.valueOf(nextRun));
            stmt.setDate(4, endDate == null ? null : Date.valueOf(endDate));
            if (maxCount == null) stmt.setNull(5, java.sql.Types.INTEGER); else stmt.setInt(5, maxCount);
            stmt.setString(6, id); stmt.setString(7, actor.username());
            if (stmt.executeUpdate() != 1) throw new ValidationException("Only a scheduled transfer with no completed payments can be edited.");
        } catch (SQLException e) { throw new BankException("Could not edit scheduled transfer.", e); }
        return find(id, actor);
    }

    public void cancel(String id, UserPrincipal actor) { setState(id, "CANCELLED", actor, "SCHEDULED", "ACTIVE", "PAUSED"); }
    public void pause(String id, UserPrincipal actor) { setState(id, "PAUSED", actor, "ACTIVE"); }
    public void resume(String id, UserPrincipal actor) { setState(id, "ACTIVE", actor, "PAUSED"); }

    private void setState(String id, String target, UserPrincipal actor, String... allowed) {
        requireCustomer(actor);
        String marks = String.join(",", java.util.Collections.nCopies(allowed.length, "?"));
        try (Connection connection = database.connection(); PreparedStatement stmt = connection.prepareStatement(
                "UPDATE scheduled_transfer SET status=?,updated_at=CURRENT_TIMESTAMP WHERE schedule_id=? AND owner_username=? AND status IN (" + marks + ")")) {
            stmt.setString(1, target); stmt.setString(2, id); stmt.setString(3, actor.username());
            for (int i = 0; i < allowed.length; i++) stmt.setString(4 + i, allowed[i]);
            if (stmt.executeUpdate() != 1) throw new ValidationException("Scheduled transfer not found or cannot be updated in its current state.");
        } catch (SQLException e) { throw new BankException("Could not update scheduled transfer.", e); }
    }

    public List<Schedule> list(UserPrincipal actor) {
        requireCustomer(actor);
        try (Connection connection = database.connection(); PreparedStatement stmt = connection.prepareStatement(
                "SELECT s.* FROM scheduled_transfer s WHERE s.owner_username=? ORDER BY s.next_run_date,s.created_at DESC")) {
            stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) { List<Schedule> out = new ArrayList<>(); while (rows.next()) out.add(readSchedule(rows)); return List.copyOf(out); }
        } catch (SQLException e) { throw new BankException("Could not load scheduled transfers.", e); }
    }

    public List<Run> history(String scheduleId, UserPrincipal actor) {
        find(scheduleId, actor);
        try (Connection connection = database.connection(); PreparedStatement stmt = connection.prepareStatement(
                "SELECT * FROM scheduled_transfer_run WHERE schedule_id=? ORDER BY created_at DESC")) {
            stmt.setString(1, scheduleId);
            try (ResultSet rows = stmt.executeQuery()) { List<Run> out = new ArrayList<>(); while (rows.next()) out.add(readRun(rows)); return List.copyOf(out); }
        } catch (SQLException e) { throw new BankException("Could not load scheduled transfer history.", e); }
    }

    public Schedule find(String id, UserPrincipal actor) {
        requireCustomer(actor);
        try (Connection connection = database.connection(); PreparedStatement stmt = connection.prepareStatement(
                "SELECT s.* FROM scheduled_transfer s WHERE s.schedule_id=? AND s.owner_username=?")) {
            stmt.setString(1, id); stmt.setString(2, actor.username());
            try (ResultSet row = stmt.executeQuery()) { if (!row.next()) throw new ValidationException("Scheduled transfer not found."); return readSchedule(row); }
        } catch (SQLException e) { throw new BankException("Could not load scheduled transfer.", e); }
    }

    /** May be called at startup and repeatedly; due dates and idempotency keys live in the database. */
    public int runDue() {
        List<String> due = new ArrayList<>();
        try (Connection connection = database.connection(); PreparedStatement stmt = connection.prepareStatement(
                "SELECT schedule_id FROM scheduled_transfer WHERE status IN ('SCHEDULED','ACTIVE') AND next_run_date<=CURRENT_DATE ORDER BY next_run_date FETCH FIRST 100 ROWS ONLY");
             ResultSet rows = stmt.executeQuery()) { while (rows.next()) due.add(rows.getString(1)); }
        catch (SQLException e) { throw new BankException("Could not check scheduled transfers.", e); }
        int processed = 0;
        for (String id : due) if (processDue(id)) processed++;
        return processed;
    }

    public synchronized void start() {
        if (worker != null && !worker.isShutdown()) return;
        worker = Executors.newSingleThreadScheduledExecutor(task -> { Thread thread = new Thread(task, "bank-scheduled-transfers"); thread.setDaemon(true); return thread; });
        worker.scheduleWithFixedDelay(() -> { try { runDue(); } catch (RuntimeException ignored) { /* next poll retries durable due work */ } }, 1, 60, TimeUnit.SECONDS);
    }

    @Override public synchronized void close() { if (worker != null) worker.shutdownNow(); worker = null; }

    private boolean processDue(String id) {
        Schedule schedule;
        try (Connection connection = database.connection(); PreparedStatement stmt = connection.prepareStatement(
                "SELECT s.* FROM scheduled_transfer s WHERE s.schedule_id=? AND s.status IN ('SCHEDULED','ACTIVE') AND s.next_run_date<=CURRENT_DATE")) {
            stmt.setString(1, id); try (ResultSet row = stmt.executeQuery()) { if (!row.next()) return false; schedule = readSchedule(row); }
        } catch (SQLException e) { throw new BankException("Could not load due transfer.", e); }
        LocalDate dueDate = schedule.nextRunDate();
        int attempt = schedule.consecutiveFailures() + 1;
        try {
            UserPrincipal owner = new UserPrincipal(schedule.owner(), Role.CUSTOMER);
            if (!beneficiaryIsActive(schedule.beneficiaryId(), schedule.owner())) throw new ValidationException("Beneficiary is inactive.");
            TransactionRecord tx = banking.transfer(schedule.sourceAccount(), schedule.recipientAccount(), schedule.amount(),
                    schedule.remarks(), owner, "scheduled:" + id + ":" + dueDate + ":" + attempt,
                    (connection, transactionId) -> completeRun(connection, schedule, attempt, transactionId));
            if (notifications != null) notifications.notify(schedule.owner(), "TRANSACTION", "Scheduled Transfer Completed",
                    "Transfer of " + schedule.amount() + " to " + schedule.nickname() + " completed (Ref: " + tx.id().substring(0, 8) + ").");
            return true;
        } catch (RuntimeException e) {
            recordFailure(schedule, attempt, e.getMessage());
            return false;
        }
    }

    private void completeRun(Connection connection, Schedule expected, int attempt, String transactionId) throws SQLException {
        Schedule current;
        try (PreparedStatement lock = connection.prepareStatement("SELECT * FROM scheduled_transfer WHERE schedule_id=? FOR UPDATE")) {
            lock.setString(1, expected.id()); try (ResultSet row = lock.executeQuery()) {
                if (!row.next()) throw new ValidationException("Scheduled transfer no longer exists.");
                current = readScheduleWithoutBeneficiary(row);
            }
        }
        if (!("SCHEDULED".equals(current.status()) || "ACTIVE".equals(current.status())) || !current.nextRunDate().equals(expected.nextRunDate()))
            throw new ValidationException("Scheduled transfer changed before execution.");
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO scheduled_transfer_run(schedule_id,scheduled_date,attempt_no,status,transaction_id) VALUES(?,?,?,'SUCCESS',?)")) {
            insert.setString(1, expected.id()); insert.setDate(2, Date.valueOf(expected.nextRunDate())); insert.setInt(3, attempt); insert.setString(4, transactionId); insert.executeUpdate();
        }
        int executions = current.executionCount() + 1;
        LocalDate next = nextDate(current.nextRunDate(), current.frequency());
        boolean done = "ONCE".equals(current.frequency()) || (current.maxCount() != null && executions >= current.maxCount())
                || (current.endDate() != null && next.isAfter(current.endDate()));
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE scheduled_transfer SET execution_count=?,consecutive_failures=0,last_error=NULL,status=?,next_run_date=?,updated_at=CURRENT_TIMESTAMP WHERE schedule_id=?")) {
            update.setInt(1, executions); update.setString(2, done ? "COMPLETED" : "ACTIVE"); update.setDate(3, Date.valueOf(next)); update.setString(4, expected.id()); update.executeUpdate();
        }
    }

    private void recordFailure(Schedule expected, int attempt, String message) {
        String error = message == null || message.isBlank() ? "Transfer failed." : message.substring(0, Math.min(500, message.length()));
        try (Connection connection = database.connection()) {
            connection.setAutoCommit(false);
            try {
                Schedule current;
                try (PreparedStatement lock = connection.prepareStatement("SELECT * FROM scheduled_transfer WHERE schedule_id=? FOR UPDATE")) {
                    lock.setString(1, expected.id()); try (ResultSet row = lock.executeQuery()) { if (!row.next()) { connection.rollback(); return; } current = readScheduleWithoutBeneficiary(row); }
                }
                if (!current.nextRunDate().equals(expected.nextRunDate()) || !("SCHEDULED".equals(current.status()) || "ACTIVE".equals(current.status()))) { connection.rollback(); return; }
                int failures = current.consecutiveFailures() + 1;
                boolean stop = "ONCE".equals(current.frequency()) || failures >= 3;
                LocalDate retryDate = current.nextRunDate().plusDays(1);
                if (current.endDate() != null && retryDate.isAfter(current.endDate())) stop = true;
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO scheduled_transfer_run(schedule_id,scheduled_date,attempt_no,status,error_message) VALUES(?,?,?,'FAILED',?)")) {
                    insert.setString(1, expected.id()); insert.setDate(2, Date.valueOf(expected.nextRunDate())); insert.setInt(3, failures); insert.setString(4, error); insert.executeUpdate();
                }
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE scheduled_transfer SET consecutive_failures=?,last_error=?,status=?,next_run_date=?,updated_at=CURRENT_TIMESTAMP WHERE schedule_id=?")) {
                    update.setInt(1, failures); update.setString(2, error); update.setString(3, stop ? "FAILED" : "ACTIVE");
                    update.setDate(4, Date.valueOf(stop ? current.nextRunDate() : retryDate)); update.setString(5, expected.id()); update.executeUpdate();
                }
                connection.commit();
            } catch (SQLException | RuntimeException e) { try { connection.rollback(); } catch (SQLException rb) { e.addSuppressed(rb); } throw e; }
        } catch (SQLException e) { throw new BankException("Could not record scheduled transfer failure.", e); }
        if (notifications != null) notifications.notify(expected.owner(), "TRANSACTION", "Scheduled Transfer Failed", error);
    }

    private boolean beneficiaryIsActive(Long id, String owner) {
        if (id == null) return false;
        try (Connection connection = database.connection(); PreparedStatement stmt = connection.prepareStatement(
                "SELECT 1 FROM beneficiary WHERE beneficiary_id=? AND owner_username=? AND is_active=TRUE")) {
            stmt.setLong(1, id); stmt.setString(2, owner); try (ResultSet row = stmt.executeQuery()) { return row.next(); }
        } catch (SQLException e) { throw new BankException("Could not verify scheduled beneficiary.", e); }
    }

    private BeneficiaryTarget beneficiary(long id, String owner) {
        try (Connection connection = database.connection(); PreparedStatement stmt = connection.prepareStatement(
                "SELECT account_no,recipient_name,nickname FROM beneficiary WHERE beneficiary_id=? AND owner_username=? AND is_active=TRUE")) {
            stmt.setLong(1, id); stmt.setString(2, owner); try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Choose an active saved beneficiary.");
                return new BeneficiaryTarget(row.getLong("account_no"), row.getString("recipient_name"), row.getString("nickname"));
            }
        } catch (SQLException e) { throw new BankException("Could not verify scheduled beneficiary.", e); }
    }

    private Schedule readSchedule(ResultSet r) throws SQLException {
        Long beneficiary = r.getLong("beneficiary_id"); if (r.wasNull()) beneficiary = null;
        return new Schedule(r.getString("schedule_id"), r.getString("owner_username"), r.getLong("source_account"), beneficiary,
                r.getLong("recipient_account"), r.getString("recipient_name"), r.getString("beneficiary_nickname"), r.getBigDecimal("amount"),
                r.getString("remarks"), r.getString("frequency"), r.getDate("next_run_date").toLocalDate(), date(r, "end_date"),
                nullableInt(r, "max_count"), r.getInt("execution_count"), r.getInt("consecutive_failures"), r.getString("status"),
                r.getString("last_error"), r.getTimestamp("created_at").toInstant());
    }

    private Schedule readScheduleWithoutBeneficiary(ResultSet r) throws SQLException {
        Long beneficiary = r.getLong("beneficiary_id"); if (r.wasNull()) beneficiary = null;
        return new Schedule(r.getString("schedule_id"), r.getString("owner_username"), r.getLong("source_account"), beneficiary,
                0L, "", "", r.getBigDecimal("amount"), r.getString("remarks"), r.getString("frequency"), r.getDate("next_run_date").toLocalDate(),
                date(r, "end_date"), nullableInt(r, "max_count"), r.getInt("execution_count"), r.getInt("consecutive_failures"),
                r.getString("status"), r.getString("last_error"), r.getTimestamp("created_at").toInstant());
    }

    private Run readRun(ResultSet r) throws SQLException {
        return new Run(r.getLong("run_id"), r.getString("schedule_id"), r.getDate("scheduled_date").toLocalDate(), r.getInt("attempt_no"),
                r.getString("status"), r.getString("transaction_id"), r.getString("error_message"), r.getTimestamp("created_at").toInstant());
    }

    private LocalDate date(ResultSet r, String field) throws SQLException { Date value = r.getDate(field); return value == null ? null : value.toLocalDate(); }
    private Integer nullableInt(ResultSet r, String field) throws SQLException { int value = r.getInt(field); return r.wasNull() ? null : value; }
    private String cleanFrequency(String value) {
        String frequency = value == null ? "" : value.trim().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("ONCE", "DAILY", "WEEKLY", "MONTHLY").contains(frequency)) throw new ValidationException("Frequency must be ONCE, DAILY, WEEKLY, or MONTHLY.");
        return frequency;
    }
    private LocalDate nextDate(LocalDate current, String frequency) {
        return switch (frequency) { case "DAILY" -> current.plusDays(1); case "WEEKLY" -> current.plusWeeks(1); case "MONTHLY" -> current.plusMonths(1); default -> current; };
    }
    private BigDecimal normalizeAmount(BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) throw new ValidationException("Transfer amount must be greater than zero.");
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_EVEN);
        if (normalized.compareTo(banking.transactionLimits().maximumPerTransaction()) > 0) throw new ValidationException("Transfer exceeds the per-transaction limit.");
        return normalized;
    }
    private void requireCustomer(UserPrincipal actor) { if (actor == null || actor.role() != Role.CUSTOMER) throw new AuthorizationException("Sign in as a customer to manage scheduled transfers."); }
}
