package com.example.bank.service;

import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.Role;
import com.example.bank.model.TransactionRecord;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Local demonstration Bill Payments & Recharges module integrated with the banking ledger. */
public final class BillPayService {
    public record BillProvider(String id, String category, String name, boolean active) { }
    public record SavedBiller(long id, String ownerUsername, String providerId, String providerName,
                              String category, String consumerId, String nickname) { }
    public record BillPayment(String id, String ownerUsername, long accountNo, String providerId,
                              String category, String consumerId, BigDecimal amount, String bankTxId, Instant paidAt) { }

    private final Database database;
    private final BankingService banking;
    private final PinService pins;
    private final NotificationService notifications;

    public BillPayService(Database database, BankingService banking, PinService pins, NotificationService notifications) {
        this.database = java.util.Objects.requireNonNull(database);
        this.banking = java.util.Objects.requireNonNull(banking);
        this.pins = java.util.Objects.requireNonNull(pins);
        this.notifications = notifications;
    }

    public List<BillProvider> listProviders(boolean includeInactive) {
        String sql = includeInactive
                ? "SELECT * FROM bill_provider ORDER BY category, provider_name"
                : "SELECT * FROM bill_provider WHERE active=TRUE ORDER BY category, provider_name";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql);
             ResultSet rows = stmt.executeQuery()) {
            List<BillProvider> out = new ArrayList<>();
            while (rows.next()) {
                out.add(new BillProvider(rows.getString("provider_id"), rows.getString("category"),
                        rows.getString("provider_name"), rows.getBoolean("active")));
            }
            return List.copyOf(out);
        } catch (SQLException e) {
            throw new BankException("Could not load bill providers.", e);
        }
    }

    public void upsertProvider(String id, String category, String name, boolean active, UserPrincipal admin) {
        if (admin == null || admin.role() != Role.ADMIN)
            throw new AuthorizationException("Only administrators can configure bill providers.");
        if (id == null || id.isBlank() || category == null || category.isBlank() || name == null || name.isBlank())
            throw new ValidationException("Provider ID, category, and name are required.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "MERGE INTO bill_provider(provider_id,category,provider_name,active) KEY(provider_id) VALUES(?,?,?,?)")) {
            stmt.setString(1, id.trim().toUpperCase());
            stmt.setString(2, category.trim().toUpperCase());
            stmt.setString(3, name.trim());
            stmt.setBoolean(4, active);
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new BankException("Could not save bill provider.", e);
        }
    }

    public BillPayment payBill(long accountNo, String providerId, String consumerId, BigDecimal amount,
                               char[] pin, boolean saveBiller, String billerNickname,
                               UserPrincipal actor, String idempotencyKey) {
        if (actor == null) throw new AuthorizationException("Sign in to pay bills.");
        pins.verifyPin(actor, pin);
        if (consumerId == null || consumerId.isBlank() || consumerId.trim().length() > 64)
            throw new ValidationException("Enter a valid consumer ID / mobile number (1–64 characters).");
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0)
            throw new ValidationException("Bill amount must be greater than zero.");
        BillProvider provider = findProvider(providerId);
        if (!provider.active()) throw new ValidationException("Selected provider is currently inactive.");
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_EVEN);
        String cleanConsumer = consumerId.trim();
        String id = UUID.randomUUID().toString();
        TransactionRecord tx = banking.withdraw(accountNo, normalized,
                "Bill Pay: " + provider.name() + " (" + cleanConsumer + ")", actor, idempotencyKey,
                (connection, bankTxId) -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO bill_payment(payment_id,owner_username,account_no,provider_id,category,consumer_id,amount,bank_tx_id,paid_at) " +
                            "VALUES(?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)")) {
                stmt.setString(1, id);
                stmt.setString(2, actor.username());
                stmt.setLong(3, accountNo);
                stmt.setString(4, provider.id());
                stmt.setString(5, provider.category());
                stmt.setString(6, cleanConsumer);
                stmt.setBigDecimal(7, normalized);
                stmt.setString(8, bankTxId);
                stmt.executeUpdate();
            }
            if (saveBiller) {
                String nick = billerNickname == null || billerNickname.isBlank() ? provider.name() : billerNickname.trim();
                try (PreparedStatement sb = connection.prepareStatement(
                        "INSERT INTO saved_biller(owner_username,provider_id,consumer_id,nickname) VALUES(?,?,?,?)")) {
                    sb.setString(1, actor.username());
                    sb.setString(2, provider.id());
                    sb.setString(3, cleanConsumer);
                    sb.setString(4, nick);
                    sb.executeUpdate();
                }
            }
        });
        if (notifications != null) {
            notifications.notify(actor.username(), "TRANSACTION", "Bill Payment Successful",
                    "Paid " + normalized + " to " + provider.name() + " (Ref: " + tx.id().substring(0, 8) + ").");
        }
        return findPaymentByBankTransaction(tx.id(), actor);
    }

    public List<SavedBiller> listSavedBillers(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view saved billers.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT s.biller_id,s.owner_username,s.provider_id,p.provider_name,p.category,s.consumer_id,s.nickname " +
                             "FROM saved_biller s JOIN bill_provider p ON p.provider_id=s.provider_id " +
                             "WHERE s.owner_username=? ORDER BY s.biller_id DESC")) {
            stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<SavedBiller> out = new ArrayList<>();
                while (rows.next()) {
                    out.add(new SavedBiller(rows.getLong("biller_id"), rows.getString("owner_username"),
                            rows.getString("provider_id"), rows.getString("provider_name"),
                            rows.getString("category"), rows.getString("consumer_id"), rows.getString("nickname")));
                }
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load saved billers.", e);
        }
    }

    public void deleteSavedBiller(long billerId, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to delete saved billers.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "DELETE FROM saved_biller WHERE biller_id=? AND owner_username=?")) {
            stmt.setLong(1, billerId);
            stmt.setString(2, actor.username());
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new BankException("Could not remove saved biller.", e);
        }
    }

    public List<BillPayment> listPayments(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view bill payment history.");
        String sql = actor.role() == Role.ADMIN
                ? "SELECT * FROM bill_payment ORDER BY paid_at DESC FETCH FIRST 200 ROWS ONLY"
                : "SELECT * FROM bill_payment WHERE owner_username=? ORDER BY paid_at DESC FETCH FIRST 200 ROWS ONLY";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            if (actor.role() != Role.ADMIN) stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<BillPayment> out = new ArrayList<>();
                while (rows.next()) out.add(readPayment(rows));
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load bill payment history.", e);
        }
    }

    private BillProvider findProvider(String id) {
        if (id == null || id.isBlank()) throw new ValidationException("Select a bill provider.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM bill_provider WHERE provider_id=?")) {
            stmt.setString(1, id.trim());
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Bill provider not found.");
                return new BillProvider(row.getString("provider_id"), row.getString("category"),
                        row.getString("provider_name"), row.getBoolean("active"));
            }
        } catch (SQLException e) {
            throw new BankException("Could not look up bill provider.", e);
        }
    }

    private BillPayment findPayment(String id, UserPrincipal actor) {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM bill_payment WHERE payment_id=?")) {
            stmt.setString(1, id);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Bill payment not found.");
                BillPayment p = readPayment(row);
                if (actor.role() != Role.ADMIN && !p.ownerUsername().equals(actor.username()))
                    throw new AuthorizationException("Access denied.");
                return p;
            }
        } catch (SQLException e) {
            throw new BankException("Could not load bill payment.", e);
        }
    }

    private BillPayment findPaymentByBankTransaction(String bankTxId, UserPrincipal actor) {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM bill_payment WHERE bank_tx_id=?")) {
            stmt.setString(1, bankTxId);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Bill payment not found.");
                BillPayment p = readPayment(row);
                if (actor.role() != Role.ADMIN && !p.ownerUsername().equals(actor.username()))
                    throw new AuthorizationException("Access denied.");
                return p;
            }
        } catch (SQLException e) {
            throw new BankException("Could not load bill payment.", e);
        }
    }

    private BillPayment readPayment(ResultSet r) throws SQLException {
        return new BillPayment(r.getString("payment_id"), r.getString("owner_username"), r.getLong("account_no"),
                r.getString("provider_id"), r.getString("category"), r.getString("consumer_id"),
                r.getBigDecimal("amount"), r.getString("bank_tx_id"), r.getTimestamp("paid_at").toInstant());
    }
}
