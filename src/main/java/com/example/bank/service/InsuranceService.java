package com.example.bank.service;

import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.Role;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Simulated Insurance catalogue, premium calculator, policy purchase, and admin review. */
public final class InsuranceService {
    public record InsurancePolicy(String id, String ownerUsername, long linkedAccount, String insuranceType,
                                  String planName, BigDecimal coverageAmount, BigDecimal annualPremium,
                                  String status, Instant appliedAt, LocalDate renewalDate, String reviewedBy) { }

    private final Database database;
    private final BankingService banking;
    private final PinService pins;
    private final NotificationService notifications;

    public InsuranceService(Database database, BankingService banking, PinService pins, NotificationService notifications) {
        this.database = java.util.Objects.requireNonNull(database);
        this.banking = java.util.Objects.requireNonNull(banking);
        this.pins = java.util.Objects.requireNonNull(pins);
        this.notifications = notifications;
    }

    public BigDecimal calculatePremium(String insuranceType, BigDecimal coverageAmount, int age) {
        if (coverageAmount == null || coverageAmount.compareTo(new BigDecimal("50000.00")) < 0)
            throw new ValidationException("Minimum coverage amount is 50000.00.");
        if (age < 18 || age > 80) throw new ValidationException("Applicant age must be between 18 and 80.");
        BigDecimal baseRatePerThousand = switch (insuranceType.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "LIFE" -> new BigDecimal("2.50");
            case "HEALTH" -> new BigDecimal("12.00");
            case "VEHICLE" -> new BigDecimal("18.50");
            case "TRAVEL" -> new BigDecimal("6.00");
            default -> throw new ValidationException("Insurance type must be LIFE, HEALTH, VEHICLE, or TRAVEL.");
        };
        BigDecimal ageFactor = age <= 35 ? BigDecimal.ONE
                : age <= 50 ? new BigDecimal("1.35") : new BigDecimal("1.80");
        return coverageAmount.divide(new BigDecimal("1000"), 4, RoundingMode.HALF_EVEN)
                .multiply(baseRatePerThousand)
                .multiply(ageFactor)
                .setScale(2, RoundingMode.HALF_EVEN);
    }

    public InsurancePolicy purchasePolicy(long linkedAccount, String insuranceType, String planName,
                                          BigDecimal coverageAmount, int age, char[] pin, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to purchase a simulated insurance policy.");
        pins.verifyPin(actor, pin);
        String cleanType = insuranceType == null ? "" : insuranceType.trim().toUpperCase(java.util.Locale.ROOT);
        String cleanPlan = planName == null || planName.isBlank() ? (cleanType + " Shield Plan (Simulated)") : planName.trim();
        BigDecimal coverage = coverageAmount.setScale(2, RoundingMode.HALF_EVEN);
        BigDecimal premium = calculatePremium(cleanType, coverage, age);
        String id = UUID.randomUUID().toString();
        String initialStatus = coverage.compareTo(new BigDecimal("2500000.00")) > 0 ? "PENDING" : "ACTIVE";
        LocalDate renewal = LocalDate.now().plusYears(1);
        banking.withdraw(linkedAccount, premium, "Simulated Insurance Premium (" + cleanType + ")", actor, null,
                (connection, bankTxId) -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                     "INSERT INTO insurance_policy(policy_id,owner_username,linked_account,insurance_type,plan_name," +
                             "coverage_amount,annual_premium,status,applied_at,renewal_date) VALUES(?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP,?)")) {
            stmt.setString(1, id);
            stmt.setString(2, actor.username());
            stmt.setLong(3, linkedAccount);
            stmt.setString(4, cleanType);
            stmt.setString(5, cleanPlan);
            stmt.setBigDecimal(6, coverage);
            stmt.setBigDecimal(7, premium);
            stmt.setString(8, initialStatus);
            stmt.setDate(9, Date.valueOf(renewal));
            stmt.executeUpdate();
            }
        });
        if (notifications != null) {
            notifications.notify(actor.username(), "TRANSACTION", "Insurance Policy " + initialStatus,
                    cleanPlan + " (Coverage " + coverage + ", Premium " + premium + ") recorded.");
        }
        return findPolicy(id, actor);
    }

    public InsurancePolicy reviewPolicy(String policyId, String status, UserPrincipal admin) {
        if (admin == null || admin.role() != Role.ADMIN)
            throw new AuthorizationException("Only administrators can review insurance policies.");
        String cleanStatus = status == null ? "" : status.trim().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("ACTIVE", "CANCELLED", "EXPIRED").contains(cleanStatus))
            throw new ValidationException("Status must be ACTIVE, CANCELLED, or EXPIRED.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "UPDATE insurance_policy SET status=?,reviewed_by=? WHERE policy_id=?")) {
            stmt.setString(1, cleanStatus);
            stmt.setString(2, admin.username());
            stmt.setString(3, policyId);
            if (stmt.executeUpdate() != 1) throw new ValidationException("Insurance policy not found.");
        } catch (SQLException e) {
            throw new BankException("Could not update insurance policy.", e);
        }
        return findPolicy(policyId, admin);
    }

    public List<InsurancePolicy> listPolicies(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view insurance policies.");
        String sql = actor.role() == Role.ADMIN
                ? "SELECT * FROM insurance_policy ORDER BY applied_at DESC"
                : "SELECT * FROM insurance_policy WHERE owner_username=? ORDER BY applied_at DESC";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            if (actor.role() != Role.ADMIN) stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<InsurancePolicy> out = new ArrayList<>();
                while (rows.next()) out.add(read(rows));
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load insurance policies.", e);
        }
    }

    public InsurancePolicy findPolicy(String policyId, UserPrincipal actor) {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM insurance_policy WHERE policy_id=?")) {
            stmt.setString(1, policyId);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Insurance policy not found.");
                InsurancePolicy policy = read(row);
                if (actor.role() != Role.ADMIN && !policy.ownerUsername().equals(actor.username()))
                    throw new AuthorizationException("You do not have access to this insurance policy.");
                return policy;
            }
        } catch (SQLException e) {
            throw new BankException("Could not load insurance policy.", e);
        }
    }

    private InsurancePolicy read(ResultSet r) throws SQLException {
        return new InsurancePolicy(r.getString("policy_id"), r.getString("owner_username"), r.getLong("linked_account"),
                r.getString("insurance_type"), r.getString("plan_name"), r.getBigDecimal("coverage_amount"),
                r.getBigDecimal("annual_premium"), r.getString("status"), r.getTimestamp("applied_at").toInstant(),
                r.getDate("renewal_date").toLocalDate(), r.getString("reviewed_by"));
    }
}
