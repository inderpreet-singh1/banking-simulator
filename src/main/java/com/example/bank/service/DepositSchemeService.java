package com.example.bank.service;

import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.TransactionRecord;
import com.example.bank.model.Role;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** Fixed Deposit (FD) and Recurring Deposit (RD) module with configurable demonstration rates. */
public final class DepositSchemeService {
    public record FixedDeposit(String id, String ownerUsername, long linkedAccount, BigDecimal principal,
                               BigDecimal interestRate, int tenureMonths, BigDecimal maturityAmount,
                               BigDecimal penaltyRate, String status, Instant openedAt, LocalDate maturityDate,
                               Instant closedAt, BigDecimal payoutAmount) { }

    public record RecurringDeposit(String id, String ownerUsername, long linkedAccount, BigDecimal monthlyInstallment,
                                   BigDecimal interestRate, int tenureMonths, int paidInstallments,
                                   BigDecimal totalDeposited, BigDecimal maturityAmount, String status,
                                   Instant openedAt, LocalDate nextDueDate, LocalDate maturityDate, Instant closedAt) { }

    private final Database database;
    private final BankingService banking;
    private final PinService pins;
    private final NotificationService notifications;

    public DepositSchemeService(Database database, BankingService banking, PinService pins, NotificationService notifications) {
        this.database = java.util.Objects.requireNonNull(database);
        this.banking = java.util.Objects.requireNonNull(banking);
        this.pins = java.util.Objects.requireNonNull(pins);
        this.notifications = notifications;
    }

    public BigDecimal fdRateForTenure(int tenureMonths) {
        String key = switch (tenureMonths) {
            case 6 -> "fd.rate.6m";
            case 12 -> "fd.rate.12m";
            case 24 -> "fd.rate.24m";
            case 36 -> "fd.rate.36m";
            case 60 -> "fd.rate.60m";
            default -> throw new ValidationException("Select an FD tenure of 6, 12, 24, 36, or 60 months.");
        };
        return settingDecimal(key, new BigDecimal("6.85"));
    }

    public BigDecimal fdPenaltyRate() {
        return settingDecimal("fd.penalty.rate", new BigDecimal("1.00"));
    }

    public BigDecimal rdDefaultRate() {
        return settingDecimal("rd.rate.default", new BigDecimal("6.60"));
    }

    public BigDecimal calculateFdMaturity(BigDecimal principal, BigDecimal annualRatePercent, int tenureMonths) {
        if (principal == null || principal.compareTo(new BigDecimal("1000.00")) < 0)
            throw new ValidationException("Minimum Fixed Deposit amount is 1000.00.");
        // Quarterly compounding: A = P * (1 + r/4)^(4 * t_years)
        BigDecimal r = annualRatePercent.divide(new BigDecimal("400"), MathContext.DECIMAL128);
        int quarters = Math.max(1, (tenureMonths * 4) / 12);
        BigDecimal factor = BigDecimal.ONE.add(r).pow(quarters, MathContext.DECIMAL128);
        return principal.multiply(factor).setScale(2, RoundingMode.HALF_EVEN);
    }

    public BigDecimal calculateRdMaturity(BigDecimal monthlyInstallment, BigDecimal annualRatePercent, int tenureMonths) {
        if (monthlyInstallment == null || monthlyInstallment.compareTo(new BigDecimal("500.00")) < 0)
            throw new ValidationException("Minimum Recurring Deposit monthly installment is 500.00.");
        if (tenureMonths < 6 || tenureMonths > 120)
            throw new ValidationException("RD tenure must be between 6 and 120 months.");
        BigDecimal n = BigDecimal.valueOf(tenureMonths);
        BigDecimal totalPrincipal = monthlyInstallment.multiply(n);
        // Simple interest approximation for monthly installments: P * n*(n+1)/2 * r/(12*100)
        BigDecimal monthsSum = n.multiply(n.add(BigDecimal.ONE)).divide(BigDecimal.valueOf(2), MathContext.DECIMAL128);
        BigDecimal interest = monthlyInstallment.multiply(monthsSum)
                .multiply(annualRatePercent)
                .divide(new BigDecimal("1200"), MathContext.DECIMAL128);
        return totalPrincipal.add(interest).setScale(2, RoundingMode.HALF_EVEN);
    }

    public FixedDeposit openFd(long accountNo, BigDecimal principal, int tenureMonths, char[] pin,
                               UserPrincipal actor, String idempotencyKey) {
        if (actor == null) throw new AuthorizationException("Sign in to open a Fixed Deposit.");
        pins.verifyPin(actor, pin);
        BigDecimal rate = fdRateForTenure(tenureMonths);
        BigDecimal penalty = fdPenaltyRate();
        BigDecimal maturity = calculateFdMaturity(principal, rate, tenureMonths);
        Instant now = Instant.now();
        LocalDate maturityDate = LocalDate.now().plusMonths(tenureMonths);
        TransactionRecord opening = banking.withdraw(accountNo, principal, actor, idempotencyKey, (connection, transactionId) -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO fixed_deposit(fd_id,owner_username,linked_account,principal_amount,interest_rate,tenure_months," +
                            "maturity_amount,penalty_rate,status,opened_at,maturity_date) VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
                stmt.setString(1, transactionId);
                stmt.setString(2, actor.username());
                stmt.setLong(3, accountNo);
                stmt.setBigDecimal(4, principal.setScale(2, RoundingMode.HALF_EVEN));
                stmt.setBigDecimal(5, rate);
                stmt.setInt(6, tenureMonths);
                stmt.setBigDecimal(7, maturity);
                stmt.setBigDecimal(8, penalty);
                stmt.setString(9, "ACTIVE");
                stmt.setTimestamp(10, Timestamp.from(now));
                stmt.setDate(11, Date.valueOf(maturityDate));
                stmt.executeUpdate();
            }
        });
        if (notifications != null) {
            notifications.notify(actor.username(), "TRANSACTION", "Fixed Deposit Opened",
                    "FD of " + principal.setScale(2, RoundingMode.HALF_EVEN) + " booked for " + tenureMonths + " months (Maturity: " + maturity + ").");
        }
        return findFd(opening.id(), actor);
    }

    public FixedDeposit prematureCloseFd(String fdId, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to close a Fixed Deposit.");
        FixedDeposit fd = findFd(fdId, actor);
        if (!"ACTIVE".equals(fd.status())) throw new ValidationException("Only active Fixed Deposits can be closed.");
        long elapsedDays = Math.max(0, ChronoUnit.DAYS.between(fd.openedAt().atZone(java.time.ZoneId.systemDefault()).toLocalDate(), LocalDate.now()));
        BigDecimal effectiveRate = fd.interestRate().subtract(fd.penaltyRate()).max(BigDecimal.ZERO);
        BigDecimal interest = fd.principal()
                .multiply(effectiveRate)
                .multiply(BigDecimal.valueOf(elapsedDays))
                .divide(new BigDecimal("36500"), 2, RoundingMode.HALF_EVEN);
        BigDecimal payout = fd.principal().add(interest).setScale(2, RoundingMode.HALF_EVEN);
        Instant now = Instant.now();
        banking.deposit(fd.linkedAccount(), payout, actor, null, (connection, transactionId) -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "UPDATE fixed_deposit SET status='CLOSED_PREMATURE',closed_at=?,payout_amount=? WHERE fd_id=? AND status='ACTIVE'")) {
                stmt.setTimestamp(1, Timestamp.from(now));
                stmt.setBigDecimal(2, payout);
                stmt.setString(3, fd.id());
                if (stmt.executeUpdate() != 1) throw new ValidationException("Only active Fixed Deposits can be closed.");
            }
        });
        if (notifications != null) {
            notifications.notify(fd.ownerUsername(), "TRANSACTION", "Fixed Deposit Closed",
                    "FD closed prematurely with payout " + payout + " credited to account " + fd.linkedAccount() + ".");
        }
        return findFd(fd.id(), actor);
    }

    public List<FixedDeposit> listFds(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view Fixed Deposits.");
        String sql = actor.role() == Role.ADMIN
                ? "SELECT * FROM fixed_deposit ORDER BY opened_at DESC"
                : "SELECT * FROM fixed_deposit WHERE owner_username=? ORDER BY opened_at DESC";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            if (actor.role() != Role.ADMIN) stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<FixedDeposit> out = new ArrayList<>();
                while (rows.next()) out.add(readFd(rows));
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load Fixed Deposits.", e);
        }
    }

    public FixedDeposit findFd(String fdId, UserPrincipal actor) {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM fixed_deposit WHERE fd_id=?")) {
            stmt.setString(1, fdId);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Fixed Deposit not found.");
                FixedDeposit fd = readFd(row);
                if (actor.role() != Role.ADMIN && !fd.ownerUsername().equals(actor.username()))
                    throw new AuthorizationException("You do not have access to this Fixed Deposit.");
                return fd;
            }
        } catch (SQLException e) {
            throw new BankException("Could not load Fixed Deposit.", e);
        }
    }

    public RecurringDeposit openRd(long accountNo, BigDecimal monthlyInstallment, int tenureMonths, char[] pin, UserPrincipal actor) {
        return openRd(accountNo, monthlyInstallment, tenureMonths, pin, actor, null);
    }

    public RecurringDeposit openRd(long accountNo, BigDecimal monthlyInstallment, int tenureMonths, char[] pin,
                                   UserPrincipal actor, String idempotencyKey) {
        if (actor == null) throw new AuthorizationException("Sign in to open a Recurring Deposit.");
        pins.verifyPin(actor, pin);
        BigDecimal rate = rdDefaultRate();
        BigDecimal maturity = calculateRdMaturity(monthlyInstallment, rate, tenureMonths);
        BigDecimal normalized = monthlyInstallment.setScale(2, RoundingMode.HALF_EVEN);
        Instant now = Instant.now();
        LocalDate nextDue = LocalDate.now().plusMonths(1);
        LocalDate maturityDate = LocalDate.now().plusMonths(tenureMonths);
        TransactionRecord opening = banking.withdraw(accountNo, normalized, actor, idempotencyKey, (connection, transactionId) -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO recurring_deposit(rd_id,owner_username,linked_account,monthly_installment,interest_rate," +
                            "tenure_months,paid_installments,total_deposited,maturity_amount,status,opened_at,next_due_date,maturity_date) " +
                            "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                stmt.setString(1, transactionId);
                stmt.setString(2, actor.username());
                stmt.setLong(3, accountNo);
                stmt.setBigDecimal(4, normalized);
                stmt.setBigDecimal(5, rate);
                stmt.setInt(6, tenureMonths);
                stmt.setInt(7, 1);
                stmt.setBigDecimal(8, normalized);
                stmt.setBigDecimal(9, maturity);
                stmt.setString(10, "ACTIVE");
                stmt.setTimestamp(11, Timestamp.from(now));
                stmt.setDate(12, Date.valueOf(nextDue));
                stmt.setDate(13, Date.valueOf(maturityDate));
                stmt.executeUpdate();
            }
        });
        if (notifications != null) {
            notifications.notify(actor.username(), "TRANSACTION", "Recurring Deposit Opened",
                    "RD of " + normalized + "/month started for " + tenureMonths + " months.");
        }
        return findRd(opening.id(), actor);
    }

    public RecurringDeposit payRdInstallment(String rdId, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to pay RD installment.");
        RecurringDeposit rd = findRd(rdId, actor);
        if (!"ACTIVE".equals(rd.status())) throw new ValidationException("This Recurring Deposit is no longer active.");
        if (rd.paidInstallments() >= rd.tenureMonths()) throw new ValidationException("All RD installments have already been paid.");
        int nextPaid = rd.paidInstallments() + 1;
        BigDecimal nextTotal = rd.totalDeposited().add(rd.monthlyInstallment());
        String nextStatus = nextPaid >= rd.tenureMonths() ? "MATURED" : "ACTIVE";
        LocalDate nextDue = rd.nextDueDate().plusMonths(1);
        banking.withdraw(rd.linkedAccount(), rd.monthlyInstallment(), actor, null, (connection, transactionId) -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "UPDATE recurring_deposit SET paid_installments=?,total_deposited=?,status=?,next_due_date=? " +
                            "WHERE rd_id=? AND status='ACTIVE' AND paid_installments=?")) {
                stmt.setInt(1, nextPaid);
                stmt.setBigDecimal(2, nextTotal);
                stmt.setString(3, nextStatus);
                stmt.setDate(4, Date.valueOf(nextDue));
                stmt.setString(5, rd.id());
                stmt.setInt(6, rd.paidInstallments());
                if (stmt.executeUpdate() != 1) throw new ValidationException("This Recurring Deposit changed; refresh and try again.");
            }
        });
        return findRd(rd.id(), actor);
    }

    public RecurringDeposit closeRd(String rdId, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to close a Recurring Deposit.");
        RecurringDeposit rd = findRd(rdId, actor);
        if ("CLOSED".equals(rd.status())) throw new ValidationException("Recurring Deposit is already closed.");
        BigDecimal payout = "MATURED".equals(rd.status()) ? rd.maturityAmount() : rd.totalDeposited();
        String expectedStatus = rd.status();
        banking.deposit(rd.linkedAccount(), payout, actor, null, (connection, transactionId) -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "UPDATE recurring_deposit SET status='CLOSED',closed_at=CURRENT_TIMESTAMP WHERE rd_id=? AND status=?")) {
                stmt.setString(1, rd.id());
                stmt.setString(2, expectedStatus);
                if (stmt.executeUpdate() != 1) throw new ValidationException("Recurring Deposit is already closed.");
            }
        });
        return findRd(rd.id(), actor);
    }

    public List<RecurringDeposit> listRds(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view Recurring Deposits.");
        String sql = actor.role() == Role.ADMIN
                ? "SELECT * FROM recurring_deposit ORDER BY opened_at DESC"
                : "SELECT * FROM recurring_deposit WHERE owner_username=? ORDER BY opened_at DESC";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            if (actor.role() != Role.ADMIN) stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<RecurringDeposit> out = new ArrayList<>();
                while (rows.next()) out.add(readRd(rows));
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load Recurring Deposits.", e);
        }
    }

    public RecurringDeposit findRd(String rdId, UserPrincipal actor) {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM recurring_deposit WHERE rd_id=?")) {
            stmt.setString(1, rdId);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Recurring Deposit not found.");
                RecurringDeposit rd = readRd(row);
                if (actor.role() != Role.ADMIN && !rd.ownerUsername().equals(actor.username()))
                    throw new AuthorizationException("You do not have access to this Recurring Deposit.");
                return rd;
            }
        } catch (SQLException e) {
            throw new BankException("Could not load Recurring Deposit.", e);
        }
    }

    private BigDecimal settingDecimal(String key, BigDecimal fallback) {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT setting_value FROM system_setting WHERE setting_key=?")) {
            stmt.setString(1, key);
            try (ResultSet row = stmt.executeQuery()) {
                return row.next() ? new BigDecimal(row.getString(1)) : fallback;
            }
        } catch (SQLException | NumberFormatException e) {
            return fallback;
        }
    }

    private FixedDeposit readFd(ResultSet r) throws SQLException {
        Timestamp closed = r.getTimestamp("closed_at");
        return new FixedDeposit(r.getString("fd_id"), r.getString("owner_username"), r.getLong("linked_account"),
                r.getBigDecimal("principal_amount"), r.getBigDecimal("interest_rate"), r.getInt("tenure_months"),
                r.getBigDecimal("maturity_amount"), r.getBigDecimal("penalty_rate"), r.getString("status"),
                r.getTimestamp("opened_at").toInstant(), r.getDate("maturity_date").toLocalDate(),
                closed == null ? null : closed.toInstant(), r.getBigDecimal("payout_amount"));
    }

    private RecurringDeposit readRd(ResultSet r) throws SQLException {
        Timestamp closed = r.getTimestamp("closed_at");
        return new RecurringDeposit(r.getString("rd_id"), r.getString("owner_username"), r.getLong("linked_account"),
                r.getBigDecimal("monthly_installment"), r.getBigDecimal("interest_rate"), r.getInt("tenure_months"),
                r.getInt("paid_installments"), r.getBigDecimal("total_deposited"), r.getBigDecimal("maturity_amount"),
                r.getString("status"), r.getTimestamp("opened_at").toInstant(),
                r.getDate("next_due_date").toLocalDate(), r.getDate("maturity_date").toLocalDate(),
                closed == null ? null : closed.toInstant());
    }
}
