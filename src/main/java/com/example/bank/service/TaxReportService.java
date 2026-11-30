package com.example.bank.service;

import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.AccountType;
import com.example.bank.model.BankAccount;
import com.example.bank.model.Role;
import com.example.bank.model.TransactionType;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Tax & Interest Summary Estimates (clearly labeled as estimates, not tax advice) + Support Tickets & Settings. */
public final class TaxReportService {
    public record TaxSummary(int year, BigDecimal estimatedSavingsInterest, BigDecimal estimatedFdInterest,
                             BigDecimal estimatedRdInterest, BigDecimal estimatedLoanInterestPaid,
                             BigDecimal totalEstimatedTaxableInterest, BigDecimal totalDeposits,
                             BigDecimal totalWithdrawals, BigDecimal totalTransfers) { }

    public record SupportTicket(String id, String username, String category, String subject,
                                String description, String status, Instant createdAt) { }

    public record SystemSetting(String key, String value, String updatedBy) { }

    private final Database database;
    private final BankingService banking;
    private final DepositSchemeService deposits;
    private final LoanService loans;

    public TaxReportService(Database database, BankingService banking, DepositSchemeService deposits, LoanService loans) {
        this.database = java.util.Objects.requireNonNull(database);
        this.banking = java.util.Objects.requireNonNull(banking);
        this.deposits = java.util.Objects.requireNonNull(deposits);
        this.loans = java.util.Objects.requireNonNull(loans);
    }

    public TaxSummary annualEstimate(int year, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view tax and interest estimates.");
        BigDecimal savingsBalance = banking.accounts(actor).stream()
                .filter(a -> a.type() == AccountType.SAVINGS)
                .map(BankAccount::balance)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal savingsInterest = savingsBalance.multiply(new BigDecimal("0.035")).setScale(2, RoundingMode.HALF_EVEN);
        BigDecimal fdInterest = deposits.listFds(actor).stream()
                .map(fd -> fd.maturityAmount().subtract(fd.principal()).max(BigDecimal.ZERO))
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_EVEN);
        BigDecimal rdInterest = deposits.listRds(actor).stream()
                .map(rd -> rd.maturityAmount().subtract(rd.monthlyInstallment().multiply(BigDecimal.valueOf(rd.tenureMonths()))).max(BigDecimal.ZERO))
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_EVEN);
        BigDecimal loanInterest = loans.listLoans(actor).stream()
                .filter(l -> "APPROVED".equals(l.status()) || "CLOSED".equals(l.status()))
                .map(LoanService.LoanRecord::totalInterest)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_EVEN);
        Map<TransactionType, BigDecimal> totals = banking.totalsByType(actor);
        return new TaxSummary(
                year,
                savingsInterest,
                fdInterest,
                rdInterest,
                loanInterest,
                savingsInterest.add(fdInterest).add(rdInterest),
                totals.getOrDefault(TransactionType.DEPOSIT, BigDecimal.ZERO),
                totals.getOrDefault(TransactionType.WITHDRAW, BigDecimal.ZERO),
                totals.getOrDefault(TransactionType.TRANSFER, BigDecimal.ZERO)
        );
    }

    public SupportTicket createTicket(String category, String subject, String description, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to submit a support or security report.");
        if (subject == null || subject.isBlank() || description == null || description.isBlank())
            throw new ValidationException("Subject and description are required.");
        String id = UUID.randomUUID().toString();
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "INSERT INTO support_ticket(ticket_id,username,category,subject,description,status,created_at) VALUES(?,?,?,?,?,'OPEN',CURRENT_TIMESTAMP)")) {
            stmt.setString(1, id);
            stmt.setString(2, actor.username());
            stmt.setString(3, category == null || category.isBlank() ? "GENERAL" : category.trim().toUpperCase());
            stmt.setString(4, subject.trim().length() <= 120 ? subject.trim() : subject.trim().substring(0, 120));
            stmt.setString(5, description.trim().length() <= 600 ? description.trim() : description.trim().substring(0, 600));
            stmt.executeUpdate();
            return listTickets(actor).stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
        } catch (SQLException e) {
            throw new BankException("Could not create support ticket.", e);
        }
    }

    public List<SupportTicket> listTickets(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view support tickets.");
        String sql = actor.role() == Role.ADMIN
                ? "SELECT * FROM support_ticket ORDER BY created_at DESC"
                : "SELECT * FROM support_ticket WHERE username=? ORDER BY created_at DESC";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            if (actor.role() != Role.ADMIN) stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<SupportTicket> out = new ArrayList<>();
                while (rows.next()) {
                    out.add(new SupportTicket(rows.getString("ticket_id"), rows.getString("username"),
                            rows.getString("category"), rows.getString("subject"),
                            rows.getString("description"), rows.getString("status"),
                            rows.getTimestamp("created_at").toInstant()));
                }
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load support tickets.", e);
        }
    }

    public List<SystemSetting> listSettings(UserPrincipal admin) {
        if (admin == null || admin.role() != Role.ADMIN)
            throw new AuthorizationException("Only administrators can view system settings.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM system_setting ORDER BY setting_key");
             ResultSet rows = stmt.executeQuery()) {
            List<SystemSetting> out = new ArrayList<>();
            while (rows.next()) {
                out.add(new SystemSetting(rows.getString("setting_key"), rows.getString("setting_value"),
                        rows.getString("updated_by")));
            }
            return List.copyOf(out);
        } catch (SQLException e) {
            throw new BankException("Could not load system settings.", e);
        }
    }

    public void updateSetting(String key, String value, UserPrincipal admin) {
        if (admin == null || admin.role() != Role.ADMIN)
            throw new AuthorizationException("Only administrators can update system settings.");
        if (key == null || key.isBlank() || value == null || value.isBlank())
            throw new ValidationException("Setting key and value are required.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "MERGE INTO system_setting(setting_key,setting_value,updated_by,updated_at) KEY(setting_key) VALUES(?,?,?,CURRENT_TIMESTAMP)")) {
            stmt.setString(1, key.trim());
            stmt.setString(2, value.trim());
            stmt.setString(3, admin.username());
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new BankException("Could not update system setting.", e);
        }
    }
}
