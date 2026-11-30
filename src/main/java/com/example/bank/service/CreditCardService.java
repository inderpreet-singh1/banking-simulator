package com.example.bank.service;

import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.Role;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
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

/** Simulated Credit Card ledger, billing, spending limits, and admin approval workflow. */
public final class CreditCardService {
    public record CreditCard(String id, String ownerUsername, String maskedNumber, String tier,
                             BigDecimal creditLimit, BigDecimal availableCredit, BigDecimal outstandingBalance,
                             BigDecimal minimumDue, int billingDay, LocalDate dueDate, BigDecimal spendingLimit,
                             String status, Instant appliedAt, String approvedBy) { }

    public record CardTransaction(String id, String cardId, String merchant, String category,
                                  BigDecimal amount, String txType, Instant createdAt) { }

    private final Database database;
    private final BankingService banking;
    private final PinService pins;
    private final NotificationService notifications;
    private final SecureRandom random = new SecureRandom();

    public CreditCardService(Database database, BankingService banking, PinService pins, NotificationService notifications) {
        this.database = java.util.Objects.requireNonNull(database);
        this.banking = java.util.Objects.requireNonNull(banking);
        this.pins = java.util.Objects.requireNonNull(pins);
        this.notifications = notifications;
    }

    public CreditCard apply(String tier, BigDecimal requestedLimit, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to apply for a credit card.");
        String cleanTier = tier == null ? "" : tier.trim().toUpperCase(java.util.Locale.ROOT);
        BigDecimal maxForTier = switch (cleanTier) {
            case "CLASSIC" -> new BigDecimal("50000.00");
            case "GOLD" -> new BigDecimal("200000.00");
            case "PLATINUM" -> new BigDecimal("500000.00");
            default -> throw new ValidationException("Select CLASSIC, GOLD, or PLATINUM credit card tier.");
        };
        if (requestedLimit == null || requestedLimit.compareTo(new BigDecimal("10000.00")) < 0
                || requestedLimit.compareTo(maxForTier) > 0) {
            throw new ValidationException("Requested limit for " + cleanTier + " must be between 10000.00 and " + maxForTier + ".");
        }
        BigDecimal limit = requestedLimit.setScale(2, RoundingMode.HALF_EVEN);
        String id = UUID.randomUUID().toString();
        String masked = "4532 XXXX XXXX " + String.format("%04d", 1000 + random.nextInt(9000));
        LocalDate dueDate = LocalDate.now().plusMonths(1).withDayOfMonth(5);
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "INSERT INTO credit_card(card_id,owner_username,masked_number,card_tier,credit_limit,available_credit," +
                             "outstanding_balance,minimum_due,billing_day,due_date,spending_limit,status,applied_at) " +
                             "VALUES(?,?,?,?,?,?,0.00,0.00,15,?,?,?,CURRENT_TIMESTAMP)")) {
            stmt.setString(1, id);
            stmt.setString(2, actor.username());
            stmt.setString(3, masked);
            stmt.setString(4, cleanTier);
            stmt.setBigDecimal(5, limit);
            stmt.setBigDecimal(6, limit);
            stmt.setDate(7, Date.valueOf(dueDate));
            stmt.setBigDecimal(8, limit);
            stmt.setString(9, "PENDING");
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new BankException("Could not submit credit card application.", e);
        }
        if (notifications != null) {
            notifications.notify(actor.username(), "TRANSACTION", "Credit Card Application Submitted",
                    "Your " + cleanTier + " credit card application (limit " + limit + ") is pending review.");
        }
        return findCard(id, actor);
    }

    public CreditCard reviewApplication(String cardId, boolean approve, UserPrincipal admin) {
        if (admin == null || admin.role() != Role.ADMIN)
            throw new AuthorizationException("Only administrators can approve or reject credit card applications.");
        CreditCard card = findCard(cardId, admin);
        if (!"PENDING".equals(card.status())) throw new ValidationException("Only pending applications can be reviewed.");
        String nextStatus = approve ? "ACTIVE" : "REJECTED";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "UPDATE credit_card SET status=?,approved_by=?,approved_at=CURRENT_TIMESTAMP WHERE card_id=?")) {
            stmt.setString(1, nextStatus);
            stmt.setString(2, admin.username());
            stmt.setString(3, card.id());
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new BankException("Could not review credit card application.", e);
        }
        if (notifications != null) {
            notifications.notify(card.ownerUsername(), "SECURITY", "Credit Card Application " + nextStatus,
                    "Your " + card.tier() + " card (" + card.maskedNumber() + ") was " + nextStatus.toLowerCase() + ".");
        }
        return findCard(card.id(), admin);
    }

    public CreditCard spend(String cardId, String merchant, String category, BigDecimal amount, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to use your credit card.");
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0)
            throw new ValidationException("Purchase amount must be greater than zero.");
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_EVEN);
        String cleanMerchant = merchant == null || merchant.isBlank() ? "Demo Merchant" : merchant.trim();
        String cleanCategory = category == null || category.isBlank() ? "RETAIL" : category.trim().toUpperCase();
        try (Connection connection = database.connection()) {
            connection.setAutoCommit(false);
            try {
                CreditCard card = lockCard(connection, cardId, actor);
                if (!"ACTIVE".equals(card.status()))
                    throw new ValidationException("Credit card is " + card.status().toLowerCase() + " and cannot be used.");
                if (normalized.compareTo(card.spendingLimit()) > 0)
                    throw new ValidationException("Purchase exceeds your configured spending limit of " + card.spendingLimit() + ".");
                if (normalized.compareTo(card.availableCredit()) > 0)
                    throw new ValidationException("Insufficient available credit (" + card.availableCredit() + ").");
                BigDecimal nextAvailable = card.availableCredit().subtract(normalized);
                BigDecimal nextOutstanding = card.outstandingBalance().add(normalized);
                BigDecimal minDue = nextOutstanding.multiply(new BigDecimal("0.05")).max(new BigDecimal("100.00"))
                        .min(nextOutstanding).setScale(2, RoundingMode.HALF_EVEN);
                try (PreparedStatement upd = connection.prepareStatement(
                        "UPDATE credit_card SET available_credit=?,outstanding_balance=?,minimum_due=? WHERE card_id=?")) {
                    upd.setBigDecimal(1, nextAvailable);
                    upd.setBigDecimal(2, nextOutstanding);
                    upd.setBigDecimal(3, minDue);
                    upd.setString(4, card.id());
                    upd.executeUpdate();
                }
                insertTx(connection, card.id(), cleanMerchant, cleanCategory, normalized, "PURCHASE");
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try { connection.rollback(); } catch (SQLException rb) { e.addSuppressed(rb); }
                throw e;
            }
        } catch (SQLException e) {
            throw new BankException("Credit card purchase failed.", e);
        }
        return findCard(cardId, actor);
    }

    public CreditCard payBill(String cardId, long fromAccount, BigDecimal amount, char[] pin,
                              UserPrincipal actor, String idempotencyKey) {
        if (actor == null) throw new AuthorizationException("Sign in to pay your credit card bill.");
        pins.verifyPin(actor, pin);
        CreditCard card = findCard(cardId, actor);
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0)
            throw new ValidationException("Payment amount must be greater than zero.");
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_EVEN);
        if (normalized.compareTo(card.outstandingBalance()) > 0)
            throw new ValidationException("Payment amount cannot exceed outstanding balance of " + card.outstandingBalance() + ".");
        banking.withdraw(fromAccount, normalized, "Credit Card Bill Payment (" + card.maskedNumber() + ")", actor, idempotencyKey,
                (connection, bankTxId) -> {
                CreditCard locked = lockCard(connection, cardId, actor);
                if (normalized.compareTo(locked.outstandingBalance()) > 0)
                    throw new ValidationException("Payment amount cannot exceed outstanding balance of " + locked.outstandingBalance() + ".");
                BigDecimal nextOutstanding = locked.outstandingBalance().subtract(normalized).max(BigDecimal.ZERO);
                BigDecimal nextAvailable = locked.creditLimit().subtract(nextOutstanding).min(locked.creditLimit());
                BigDecimal nextMinDue = nextOutstanding.compareTo(BigDecimal.ZERO) == 0 ? BigDecimal.ZERO
                        : locked.minimumDue().subtract(normalized).max(BigDecimal.ZERO);
                try (PreparedStatement upd = connection.prepareStatement(
                        "UPDATE credit_card SET available_credit=?,outstanding_balance=?,minimum_due=? WHERE card_id=?")) {
                    upd.setBigDecimal(1, nextAvailable);
                    upd.setBigDecimal(2, nextOutstanding);
                    upd.setBigDecimal(3, nextMinDue);
                    upd.setString(4, locked.id());
                    upd.executeUpdate();
                }
                insertTx(connection, locked.id(), "Card Bill Payment", "PAYMENT", normalized, "PAYMENT");
        });
        if (notifications != null) {
            notifications.notify(actor.username(), "TRANSACTION", "Credit Card Payment Received",
                    "Paid " + normalized + " toward card " + card.maskedNumber() + ".");
        }
        return findCard(cardId, actor);
    }

    public CreditCard updateControls(String cardId, BigDecimal spendingLimit, boolean block, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to update card controls.");
        CreditCard card = findCard(cardId, actor);
        if ("PENDING".equals(card.status()) || "REJECTED".equals(card.status()))
            throw new ValidationException("Controls cannot be modified for a " + card.status().toLowerCase() + " card.");
        BigDecimal nextLimit = spendingLimit == null ? card.spendingLimit() : spendingLimit.setScale(2, RoundingMode.HALF_EVEN);
        if (nextLimit.compareTo(BigDecimal.ZERO) <= 0 || nextLimit.compareTo(card.creditLimit()) > 0)
            throw new ValidationException("Spending limit must be between 1.00 and " + card.creditLimit() + ".");
        String nextStatus = block ? "BLOCKED" : "ACTIVE";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "UPDATE credit_card SET spending_limit=?,status=? WHERE card_id=?")) {
            stmt.setBigDecimal(1, nextLimit);
            stmt.setString(2, nextStatus);
            stmt.setString(3, card.id());
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new BankException("Could not update card controls.", e);
        }
        return findCard(card.id(), actor);
    }

    public List<CreditCard> listCards(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view credit cards.");
        String sql = actor.role() == Role.ADMIN
                ? "SELECT * FROM credit_card ORDER BY applied_at DESC"
                : "SELECT * FROM credit_card WHERE owner_username=? ORDER BY applied_at DESC";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            if (actor.role() != Role.ADMIN) stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<CreditCard> out = new ArrayList<>();
                while (rows.next()) out.add(readCard(rows));
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load credit cards.", e);
        }
    }

    public List<CardTransaction> listTransactions(String cardId, UserPrincipal actor) {
        findCard(cardId, actor);
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT * FROM credit_card_transaction WHERE card_id=? ORDER BY created_at DESC")) {
            stmt.setString(1, cardId);
            try (ResultSet rows = stmt.executeQuery()) {
                List<CardTransaction> out = new ArrayList<>();
                while (rows.next()) {
                    out.add(new CardTransaction(rows.getString("tx_id"), rows.getString("card_id"),
                            rows.getString("merchant"), rows.getString("category"),
                            rows.getBigDecimal("amount"), rows.getString("tx_type"),
                            rows.getTimestamp("created_at").toInstant()));
                }
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load credit card statement.", e);
        }
    }

    public CreditCard findCard(String cardId, UserPrincipal actor) {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM credit_card WHERE card_id=?")) {
            stmt.setString(1, cardId);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Credit card not found.");
                CreditCard card = readCard(row);
                if (actor.role() != Role.ADMIN && !card.ownerUsername().equals(actor.username()))
                    throw new AuthorizationException("You do not have access to this credit card.");
                return card;
            }
        } catch (SQLException e) {
            throw new BankException("Could not load credit card.", e);
        }
    }

    private CreditCard lockCard(Connection connection, String cardId, UserPrincipal actor) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement("SELECT * FROM credit_card WHERE card_id=? FOR UPDATE")) {
            stmt.setString(1, cardId);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Credit card not found.");
                CreditCard card = readCard(row);
                if (actor.role() != Role.ADMIN && !card.ownerUsername().equals(actor.username()))
                    throw new AuthorizationException("You do not have access to this credit card.");
                return card;
            }
        }
    }

    private void insertTx(Connection connection, String cardId, String merchant, String category,
                          BigDecimal amount, String txType) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "INSERT INTO credit_card_transaction(tx_id,card_id,merchant,category,amount,tx_type,created_at) VALUES(?,?,?,?,?,?,CURRENT_TIMESTAMP)")) {
            stmt.setString(1, UUID.randomUUID().toString());
            stmt.setString(2, cardId);
            stmt.setString(3, merchant.length() <= 100 ? merchant : merchant.substring(0, 100));
            stmt.setString(4, category);
            stmt.setBigDecimal(5, amount);
            stmt.setString(6, txType);
            stmt.executeUpdate();
        }
    }

    private CreditCard readCard(ResultSet r) throws SQLException {
        return new CreditCard(r.getString("card_id"), r.getString("owner_username"), r.getString("masked_number"),
                r.getString("card_tier"), r.getBigDecimal("credit_limit"), r.getBigDecimal("available_credit"),
                r.getBigDecimal("outstanding_balance"), r.getBigDecimal("minimum_due"), r.getInt("billing_day"),
                r.getDate("due_date").toLocalDate(), r.getBigDecimal("spending_limit"), r.getString("status"),
                r.getTimestamp("applied_at").toInstant(), r.getString("approved_by"));
    }
}
