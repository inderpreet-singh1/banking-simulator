package com.example.bank.service;

import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.Role;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Loans module with reducing-balance EMI calculation, admin approval workflow, and repayments. */
public final class LoanService {
    public record EmiSummary(BigDecimal emi, BigDecimal totalInterest, BigDecimal totalRepayment) { }

    public record LoanRecord(String id, String ownerUsername, long linkedAccount, String loanType,
                             BigDecimal principal, BigDecimal interestRate, int tenureMonths,
                             BigDecimal emiAmount, BigDecimal totalInterest, BigDecimal totalRepayment,
                             BigDecimal outstandingBalance, String status, Instant appliedAt,
                             String reviewedBy, String reviewNotes) { }

    public record LoanRepayment(long id, String loanId, int installmentNo, BigDecimal amount,
                                BigDecimal principalComponent, BigDecimal interestComponent,
                                BigDecimal remainingBalance, Instant paidAt) { }

    public record AmortizationRow(int installmentNo, BigDecimal emi, BigDecimal principalComponent,
                                  BigDecimal interestComponent, BigDecimal closingBalance) { }

    private final Database database;
    private final BankingService banking;
    private final PinService pins;
    private final NotificationService notifications;

    public LoanService(Database database, BankingService banking, PinService pins, NotificationService notifications) {
        this.database = java.util.Objects.requireNonNull(database);
        this.banking = java.util.Objects.requireNonNull(banking);
        this.pins = java.util.Objects.requireNonNull(pins);
        this.notifications = notifications;
    }

    public BigDecimal defaultRateForType(String loanType) {
        return switch (loanType.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "PERSONAL" -> new BigDecimal("12.50");
            case "HOME" -> new BigDecimal("8.50");
            case "EDUCATION" -> new BigDecimal("9.25");
            case "VEHICLE" -> new BigDecimal("9.75");
            default -> throw new ValidationException("Loan type must be PERSONAL, HOME, EDUCATION, or VEHICLE.");
        };
    }

    public EmiSummary calculateEmi(BigDecimal principal, BigDecimal annualRatePercent, int tenureMonths) {
        if (principal == null || principal.compareTo(new BigDecimal("10000.00")) < 0)
            throw new ValidationException("Loan principal must be at least 10000.00.");
        if (annualRatePercent == null || annualRatePercent.compareTo(BigDecimal.ZERO) <= 0)
            throw new ValidationException("Interest rate must be positive.");
        if (tenureMonths < 3 || tenureMonths > 360)
            throw new ValidationException("Tenure must be between 3 and 360 months.");

        BigDecimal monthlyRate = annualRatePercent.divide(new BigDecimal("1200"), MathContext.DECIMAL128);
        BigDecimal onePlusR = BigDecimal.ONE.add(monthlyRate);
        BigDecimal factor = onePlusR.pow(tenureMonths, MathContext.DECIMAL128);
        BigDecimal numerator = principal.multiply(monthlyRate, MathContext.DECIMAL128).multiply(factor, MathContext.DECIMAL128);
        BigDecimal denominator = factor.subtract(BigDecimal.ONE, MathContext.DECIMAL128);
        BigDecimal emi = numerator.divide(denominator, 2, RoundingMode.HALF_EVEN);
        BigDecimal totalRepayment = emi.multiply(BigDecimal.valueOf(tenureMonths)).setScale(2, RoundingMode.HALF_EVEN);
        BigDecimal totalInterest = totalRepayment.subtract(principal).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_EVEN);
        return new EmiSummary(emi, totalInterest, totalRepayment);
    }

    public LoanRecord apply(long linkedAccount, String loanType, BigDecimal principal, int tenureMonths, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to apply for a loan.");
        banking.getAccount(linkedAccount, actor);
        String cleanType = loanType == null ? "" : loanType.trim().toUpperCase(java.util.Locale.ROOT);
        BigDecimal rate = defaultRateForType(cleanType);
        BigDecimal normalizedPrincipal = principal.setScale(2, RoundingMode.HALF_EVEN);
        EmiSummary emi = calculateEmi(normalizedPrincipal, rate, tenureMonths);
        String id = UUID.randomUUID().toString();
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "INSERT INTO loan_application(loan_id,owner_username,linked_account,loan_type,principal_amount," +
                             "interest_rate,tenure_months,emi_amount,total_interest,total_repayment,outstanding_balance," +
                             "status,applied_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)")) {
            stmt.setString(1, id);
            stmt.setString(2, actor.username());
            stmt.setLong(3, linkedAccount);
            stmt.setString(4, cleanType);
            stmt.setBigDecimal(5, normalizedPrincipal);
            stmt.setBigDecimal(6, rate);
            stmt.setInt(7, tenureMonths);
            stmt.setBigDecimal(8, emi.emi());
            stmt.setBigDecimal(9, emi.totalInterest());
            stmt.setBigDecimal(10, emi.totalRepayment());
            stmt.setBigDecimal(11, normalizedPrincipal);
            stmt.setString(12, "PENDING");
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new BankException("Could not submit loan application.", e);
        }
        if (notifications != null) {
            notifications.notify(actor.username(), "TRANSACTION", "Loan Application Submitted",
                    "Your " + cleanType + " loan application for " + normalizedPrincipal + " is pending admin review.");
        }
        return findLoan(id, actor);
    }

    public LoanRecord review(String loanId, boolean approve, String notes, UserPrincipal admin) {
        if (admin == null || admin.role() != Role.ADMIN)
            throw new AuthorizationException("Only administrators can approve or reject loan applications.");
        LoanRecord loan = findLoan(loanId, admin);
        if (!"PENDING".equals(loan.status())) throw new ValidationException("Only pending loan applications can be reviewed.");
        String nextStatus = approve ? "APPROVED" : "REJECTED";
        String cleanNotes = notes == null ? null : notes.trim();
        if (approve) {
            banking.deposit(loan.linkedAccount(), loan.principal(),
                    "Loan Disbursement (" + loan.loanType() + " #" + loan.id().substring(0, 8) + ")", admin, null,
                    (connection, txId) -> updateReview(connection, loan.id(), admin.username(), cleanNotes, nextStatus));
        } else try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "UPDATE loan_application SET status='REJECTED',reviewed_by=?,reviewed_at=CURRENT_TIMESTAMP,review_notes=? WHERE loan_id=? AND status='PENDING'")) {
            stmt.setString(1, admin.username());
            stmt.setString(2, cleanNotes);
            stmt.setString(3, loan.id());
            if (stmt.executeUpdate() != 1) throw new ValidationException("Only pending loan applications can be reviewed.");
        } catch (SQLException e) {
            throw new BankException("Could not update loan application.", e);
        }
        if (notifications != null) {
            notifications.notify(loan.ownerUsername(), "TRANSACTION", "Loan Application " + nextStatus,
                    "Your " + loan.loanType() + " loan of " + loan.principal() + " was " + nextStatus.toLowerCase() + ".");
        }
        return findLoan(loan.id(), admin);
    }

    public LoanRecord payInstallment(String loanId, BigDecimal paymentAmount, char[] pin,
                                     UserPrincipal actor, String idempotencyKey) {
        if (actor == null) throw new AuthorizationException("Sign in to make a loan payment.");
        pins.verifyPin(actor, pin);
        LoanRecord loan = findLoan(loanId, actor);
        if (!"APPROVED".equals(loan.status()))
            throw new ValidationException("Payments can only be made on approved active loans.");
        BigDecimal amount = paymentAmount == null ? loan.emiAmount() : paymentAmount.setScale(2, RoundingMode.HALF_EVEN);
        if (amount.compareTo(BigDecimal.ZERO) <= 0)
            throw new ValidationException("Payment amount must be greater than zero.");
        if (paymentAmount == null) {
            BigDecimal monthlyRate = loan.interestRate().divide(new BigDecimal("1200"), MathContext.DECIMAL128);
            BigDecimal payoff = loan.outstandingBalance().add(loan.outstandingBalance().multiply(monthlyRate).setScale(2, RoundingMode.HALF_EVEN));
            amount = amount.min(payoff);
        }

        final BigDecimal payment = amount;
        banking.withdraw(loan.linkedAccount(), payment,
                "Loan Repayment (" + loan.loanType() + " #" + loan.id().substring(0, 8) + ")", actor, idempotencyKey,
                (connection, txId) -> {
                LoanRecord current = lockLoan(connection, loan.id(), actor);
                if (!"APPROVED".equals(current.status()))
                    throw new ValidationException("Payments can only be made on approved active loans.");
                BigDecimal monthlyRate = current.interestRate().divide(new BigDecimal("1200"), MathContext.DECIMAL128);
                BigDecimal interestComp = current.outstandingBalance().multiply(monthlyRate).setScale(2, RoundingMode.HALF_EVEN);
                BigDecimal maxPayoff = current.outstandingBalance().add(interestComp);
                if (payment.compareTo(maxPayoff) > 0)
                    throw new ValidationException("Payment exceeds the current payoff amount of " + maxPayoff + ".");
                BigDecimal principalComp = payment.subtract(interestComp).max(BigDecimal.ZERO);
                BigDecimal remaining = current.outstandingBalance().subtract(principalComp).max(BigDecimal.ZERO);
                String nextStatus = remaining.compareTo(BigDecimal.ZERO) == 0 ? "CLOSED" : "APPROVED";
                int nextNo = 1;
                try (PreparedStatement maxStmt = connection.prepareStatement(
                        "SELECT COALESCE(MAX(installment_no),0)+1 FROM loan_repayment WHERE loan_id=?")) {
                    maxStmt.setString(1, loan.id());
                    try (ResultSet maxRow = maxStmt.executeQuery()) { if (maxRow.next()) nextNo = maxRow.getInt(1); }
                }
                try (PreparedStatement ins = connection.prepareStatement(
                        "INSERT INTO loan_repayment(loan_id,installment_no,amount,principal_component,interest_component,remaining_balance,paid_at) " +
                                "VALUES(?,?,?,?,?,?,CURRENT_TIMESTAMP)")) {
                    ins.setString(1, loan.id());
                    ins.setInt(2, nextNo);
                    ins.setBigDecimal(3, payment);
                    ins.setBigDecimal(4, principalComp);
                    ins.setBigDecimal(5, interestComp);
                    ins.setBigDecimal(6, remaining);
                    ins.executeUpdate();
                }
                try (PreparedStatement upd = connection.prepareStatement(
                        "UPDATE loan_application SET outstanding_balance=?,status=? WHERE loan_id=?")) {
                    upd.setBigDecimal(1, remaining);
                    upd.setString(2, nextStatus);
                    upd.setString(3, loan.id());
                    if (upd.executeUpdate() != 1) throw new ValidationException("Loan record not found.");
                }
        });
        return findLoan(loan.id(), actor);
    }

    public List<AmortizationRow> amortizationSchedule(String loanId, UserPrincipal actor) {
        LoanRecord loan = findLoan(loanId, actor);
        List<AmortizationRow> schedule = new ArrayList<>();
        BigDecimal balance = loan.principal();
        BigDecimal monthlyRate = loan.interestRate().divide(new BigDecimal("1200"), MathContext.DECIMAL128);
        for (int i = 1; i <= loan.tenureMonths() && balance.compareTo(BigDecimal.ZERO) > 0; i++) {
            BigDecimal interest = balance.multiply(monthlyRate).setScale(2, RoundingMode.HALF_EVEN);
            BigDecimal principalPart = loan.emiAmount().subtract(interest);
            if (principalPart.compareTo(balance) > 0 || i == loan.tenureMonths()) {
                principalPart = balance;
            }
            balance = balance.subtract(principalPart).max(BigDecimal.ZERO);
            schedule.add(new AmortizationRow(i, principalPart.add(interest), principalPart, interest, balance));
        }
        return List.copyOf(schedule);
    }

    public List<LoanRecord> listLoans(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view loans.");
        String sql = actor.role() == Role.ADMIN
                ? "SELECT * FROM loan_application ORDER BY applied_at DESC"
                : "SELECT * FROM loan_application WHERE owner_username=? ORDER BY applied_at DESC";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            if (actor.role() != Role.ADMIN) stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<LoanRecord> out = new ArrayList<>();
                while (rows.next()) out.add(readLoan(rows));
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load loans.", e);
        }
    }

    public List<LoanRepayment> repaymentHistory(String loanId, UserPrincipal actor) {
        findLoan(loanId, actor);
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT * FROM loan_repayment WHERE loan_id=? ORDER BY installment_no DESC")) {
            stmt.setString(1, loanId);
            try (ResultSet rows = stmt.executeQuery()) {
                List<LoanRepayment> out = new ArrayList<>();
                while (rows.next()) {
                    out.add(new LoanRepayment(rows.getLong("repayment_id"), rows.getString("loan_id"),
                            rows.getInt("installment_no"), rows.getBigDecimal("amount"),
                            rows.getBigDecimal("principal_component"), rows.getBigDecimal("interest_component"),
                            rows.getBigDecimal("remaining_balance"), rows.getTimestamp("paid_at").toInstant()));
                }
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load loan repayment history.", e);
        }
    }

    public LoanRecord findLoan(String loanId, UserPrincipal actor) {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM loan_application WHERE loan_id=?")) {
            stmt.setString(1, loanId);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Loan record not found.");
                LoanRecord loan = readLoan(row);
                if (actor.role() != Role.ADMIN && !loan.ownerUsername().equals(actor.username()))
                    throw new AuthorizationException("You do not have access to this loan.");
                return loan;
            }
        } catch (SQLException e) {
            throw new BankException("Could not load loan record.", e);
        }
    }

    private LoanRecord readLoan(ResultSet r) throws SQLException {
        return new LoanRecord(r.getString("loan_id"), r.getString("owner_username"), r.getLong("linked_account"),
                r.getString("loan_type"), r.getBigDecimal("principal_amount"), r.getBigDecimal("interest_rate"),
                r.getInt("tenure_months"), r.getBigDecimal("emi_amount"), r.getBigDecimal("total_interest"),
                r.getBigDecimal("total_repayment"), r.getBigDecimal("outstanding_balance"), r.getString("status"),
                r.getTimestamp("applied_at").toInstant(), r.getString("reviewed_by"), r.getString("review_notes"));
    }

    private LoanRecord lockLoan(Connection connection, String loanId, UserPrincipal actor) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement("SELECT * FROM loan_application WHERE loan_id=? FOR UPDATE")) {
            stmt.setString(1, loanId);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Loan record not found.");
                LoanRecord loan = readLoan(row);
                if (actor.role() != Role.ADMIN && !loan.ownerUsername().equals(actor.username()))
                    throw new AuthorizationException("You do not have access to this loan.");
                return loan;
            }
        }
    }

    private void updateReview(Connection connection, String loanId, String reviewer, String notes, String status) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "UPDATE loan_application SET status=?,reviewed_by=?,reviewed_at=CURRENT_TIMESTAMP,review_notes=? WHERE loan_id=? AND status='PENDING'")) {
            stmt.setString(1, status);
            stmt.setString(2, reviewer);
            stmt.setString(3, notes);
            stmt.setString(4, loanId);
            if (stmt.executeUpdate() != 1) throw new ValidationException("Only pending loan applications can be reviewed.");
        }
    }
}
