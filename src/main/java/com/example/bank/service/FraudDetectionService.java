package com.example.bank.service;

import com.example.bank.dao.FraudAlertDao;
import com.example.bank.dao.FraudRuleDao;
import com.example.bank.dao.TransactionDao;
import com.example.bank.db.Database;
import com.example.bank.model.FraudAlert;
import com.example.bank.model.FraudAlertStatus;
import com.example.bank.model.FraudAnalyticsSnapshot;
import com.example.bank.model.FraudRuleConfig;
import com.example.bank.model.TransactionRecord;
import com.example.bank.model.TransactionStatus;
import com.example.bank.model.TransactionType;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Configurable, rule-based fraud alerts. Rules annotate transactions and never block or roll back money movement. */
public final class FraudDetectionService {
    private static final Logger LOG = Logger.getLogger(FraudDetectionService.class.getName());
    private final Database database;
    private final TransactionDao transactions = new TransactionDao();
    private final FraudAlertDao alerts = new FraudAlertDao();
    private final FraudRuleDao rules = new FraudRuleDao();
    private final BigDecimal largeAmount;
    private final int rapidCount;
    private final Duration rapidWindow;
    private final int failureCount;
    private final Duration failureWindow;
    private final int withdrawalCount;
    private final Duration withdrawalWindow;
    private volatile Map<String, FraudRuleConfig> ruleCache = Map.of();
    private volatile long ruleCacheExpiresAt;

    public FraudDetectionService(Database database) {
        this(database, decimalEnv("BANK_FRAUD_LARGE_AMOUNT", "10000.00"),
                intEnv("BANK_FRAUD_RAPID_COUNT", 10), Duration.ofSeconds(intEnv("BANK_FRAUD_RAPID_WINDOW_SECONDS", 60)),
                intEnv("BANK_FRAUD_FAILURE_COUNT", 3), Duration.ofMinutes(intEnv("BANK_FRAUD_FAILURE_WINDOW_MINUTES", 15)),
                intEnv("BANK_FRAUD_WITHDRAWAL_COUNT", 3), Duration.ofMinutes(intEnv("BANK_FRAUD_WITHDRAWAL_WINDOW_MINUTES", 10)));
    }

    public FraudDetectionService(Database database, BigDecimal largeAmount, int rapidCount, Duration rapidWindow,
                                 int failureCount, Duration failureWindow, int withdrawalCount, Duration withdrawalWindow) {
        this.database = java.util.Objects.requireNonNull(database);
        this.largeAmount = java.util.Objects.requireNonNull(largeAmount);
        this.rapidCount = positive(rapidCount, "rapid transaction threshold");
        this.rapidWindow = positive(rapidWindow, "rapid transaction window");
        this.failureCount = positive(failureCount, "failed transaction threshold");
        this.failureWindow = positive(failureWindow, "failed transaction window");
        this.withdrawalCount = positive(withdrawalCount, "withdrawal pattern threshold");
        this.withdrawalWindow = positive(withdrawalWindow, "withdrawal pattern window");
        if (largeAmount.signum() <= 0) throw new IllegalArgumentException("Large transaction threshold must be positive.");
    }

    public void inspect(TransactionRecord transaction) {
        List<AlertCandidate> candidates = new ArrayList<>();
        if (isMoneyMovement(transaction.type()) && transaction.amount().compareTo(largeAmount) >= 0)
            candidates.add(new AlertCandidate("LARGE_AMOUNT", "HIGH", "Transaction amount " + transaction.amount().toPlainString() + " meets or exceeds the configured large-transaction threshold."));
        try (Connection connection = database.connection()) {
            Instant at = transaction.createdAt();
            if (isMoneyMovement(transaction.type()) && transactions.countActorSince(connection, transaction.actorUsername(), at.minus(rapidWindow)) >= rapidCount)
                candidates.add(new AlertCandidate("RAPID_ACTIVITY", "MEDIUM", "The customer reached the configured transaction frequency threshold within " + rapidWindow.toMinutes() + " minute(s)."));
            if (transaction.status() == TransactionStatus.FAILED && transactions.countActorFailuresSince(connection, transaction.actorUsername(), at.minus(failureWindow)) >= failureCount)
                candidates.add(new AlertCandidate("REPEATED_FAILURES", "HIGH", "The customer has repeated failed transactions within " + failureWindow.toMinutes() + " minute(s)."));
            if (transaction.type() == TransactionType.WITHDRAW &&
                    transactions.countWithdrawalsSince(connection, transaction.actorUsername(), transaction.sourceAccount(), at.minus(withdrawalWindow)) >= withdrawalCount)
                candidates.add(new AlertCandidate("WITHDRAWAL_PATTERN", "HIGH", "Repeated withdrawal attempts were detected on account " + transaction.sourceAccount() + " within " + withdrawalWindow.toMinutes() + " minute(s)."));
            Map<String, FraudRuleConfig> configurations = ruleSettings();
            List<AlertCandidate> triggered = candidates.stream()
                    .filter(candidate -> configurations.containsKey(candidate.ruleCode()) && configurations.get(candidate.ruleCode()).enabled())
                    .toList();
            int riskScore = Math.min(100, triggered.stream()
                    .mapToInt(candidate -> configurations.get(candidate.ruleCode()).weight()).sum());
            for (AlertCandidate candidate : triggered) {
                alerts.insertIfAbsent(connection, new FraudAlert(UUID.randomUUID().toString(), transaction.id(),
                        transaction.actorUsername(), transaction.sourceAccount() != null ? transaction.sourceAccount() : transaction.destinationAccount(),
                        candidate.ruleCode(), candidate.severity(), candidate.description(), Instant.now(), false,
                        FraudAlertStatus.NEW, null, null, riskScore));
            }
        } catch (SQLException | RuntimeException e) {
            // Alerts are an audit aid. A detector/storage outage must not change a committed banking result.
            LOG.log(Level.SEVERE, "Could not evaluate fraud alerts for transaction " + transaction.id(), e);
        }
    }

    public List<FraudAlert> recentAlerts(int limit) {
        try (Connection connection = database.connection()) { return alerts.recent(connection, limit); }
        catch (SQLException e) { throw new com.example.bank.exception.BankException("Could not retrieve fraud alerts.", e); }
    }

    public List<FraudAlert> searchAlerts(String ruleCode, FraudAlertStatus status, String query,
                                         LocalDate from, LocalDate through, int limit) {
        try (Connection connection = database.connection()) {
            return alerts.search(connection, ruleCode, status == null ? null : status.name(), query, from, through, limit);
        } catch (SQLException e) { throw new com.example.bank.exception.BankException("Could not search fraud alerts.", e); }
    }

    public List<FraudRuleConfig> rules() {
        try (Connection connection = database.connection()) {
            List<FraudRuleConfig> current = rules.list(connection);
            ruleCache = current.stream().collect(java.util.stream.Collectors.toUnmodifiableMap(FraudRuleConfig::ruleCode, rule -> rule));
            ruleCacheExpiresAt = System.nanoTime() + Duration.ofSeconds(1).toNanos();
            return current;
        }
        catch (SQLException e) { throw new com.example.bank.exception.BankException("Could not retrieve fraud rules.", e); }
    }

    private Map<String, FraudRuleConfig> ruleSettings() throws SQLException {
        long now = System.nanoTime();
        if (now < ruleCacheExpiresAt && !ruleCache.isEmpty()) return ruleCache;
        synchronized (this) {
            now = System.nanoTime();
            if (now < ruleCacheExpiresAt && !ruleCache.isEmpty()) return ruleCache;
            try (Connection connection = database.connection()) {
                ruleCache = rules.list(connection).stream()
                        .collect(java.util.stream.Collectors.toUnmodifiableMap(FraudRuleConfig::ruleCode, rule -> rule));
                ruleCacheExpiresAt = now + Duration.ofSeconds(1).toNanos();
                return ruleCache;
            }
        }
    }

    public FraudAnalyticsSnapshot analytics() {
        try (Connection connection = database.connection()) { return alerts.analytics(connection); }
        catch (SQLException e) { throw new com.example.bank.exception.BankException("Could not generate fraud analytics.", e); }
    }

    public FraudRuleConfig updateRule(String code, boolean enabled, int weight, String username) {
        if (weight < 1 || weight > 100)
            throw new com.example.bank.exception.ValidationException("Fraud risk weight must be between 1 and 100.");
        try (Connection connection = database.connection()) {
            connection.setAutoCommit(false);
            try {
                rules.update(connection, code, enabled, weight, username, Instant.now());
                FraudRuleConfig updated = rules.list(connection).stream()
                        .filter(rule -> rule.ruleCode().equals(code)).findFirst().orElseThrow();
                connection.commit();
                ruleCacheExpiresAt = 0;
                return updated;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new com.example.bank.exception.BankException("Could not update fraud rule.", e);
        }
    }

    public FraudAlert review(String id, FraudAlertStatus status, String reviewer, String notes) {
        try (Connection connection = database.connection()) {
            connection.setAutoCommit(false);
            try {
                alerts.review(connection, id, status, reviewer, notes, Instant.now());
                FraudAlert updated = alerts.find(connection, id);
                if (updated == null) throw new com.example.bank.exception.ValidationException("Fraud alert not found.");
                connection.commit();
                return updated;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) { throw new com.example.bank.exception.BankException("Could not update fraud alert review status.", e); }
    }

    private boolean isMoneyMovement(TransactionType type) {
        return type == TransactionType.DEPOSIT || type == TransactionType.WITHDRAW || type == TransactionType.TRANSFER || type == TransactionType.REVERSAL;
    }

    private static int intEnv(String name, int fallback) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) return fallback;
        try { return Integer.parseInt(value); }
        catch (NumberFormatException e) { throw new IllegalArgumentException(name + " must be an integer.", e); }
    }

    private static BigDecimal decimalEnv(String name, String fallback) {
        String value = System.getenv(name);
        try { return new BigDecimal(value == null || value.isBlank() ? fallback : value); }
        catch (NumberFormatException e) { throw new IllegalArgumentException(name + " must be a decimal amount.", e); }
    }

    private static int positive(int value, String name) {
        if (value < 1) throw new IllegalArgumentException(name + " must be positive.");
        return value;
    }

    private static Duration positive(Duration value, String name) {
        if (value.isZero() || value.isNegative()) throw new IllegalArgumentException(name + " must be positive.");
        return value;
    }

    private record AlertCandidate(String ruleCode, String severity, String description) { }
}
