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
import java.util.Locale;
import java.util.UUID;

/** Internal BHIM UPI-style simulator integrated with the banking ledger (no real NPCI connectivity). */
public final class UpiService {
    public record UpiProfile(String upiId, String ownerUsername, long linkedAccount, boolean active, Instant createdAt) { }
    public record UpiTransaction(String id, String payerUpi, String payeeUpi, BigDecimal amount,
                                 String note, String txKind, String status, String bankTxId, Instant createdAt) { }

    private final Database database;
    private final BankingService banking;
    private final PinService pins;
    private final NotificationService notifications;

    public UpiService(Database database, BankingService banking, PinService pins, NotificationService notifications) {
        this.database = java.util.Objects.requireNonNull(database);
        this.banking = java.util.Objects.requireNonNull(banking);
        this.pins = java.util.Objects.requireNonNull(pins);
        this.notifications = notifications;
    }

    public UpiProfile createProfile(String handlePrefix, long linkedAccount, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to create a simulated UPI ID.");
        banking.getAccount(linkedAccount, actor);
        String prefix = handlePrefix == null ? actor.username() : handlePrefix.trim().toLowerCase(Locale.ROOT);
        if (prefix.contains("@")) prefix = prefix.substring(0, prefix.indexOf('@'));
        if (!prefix.matches("[a-z0-9._-]{3,32}"))
            throw new ValidationException("UPI handle prefix must be 3–32 lowercase letters, digits, dots, or underscores.");
        String upiId = prefix + "@simbank";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "INSERT INTO upi_profile(upi_id,owner_username,linked_account,active,created_at) VALUES(?,?,?,TRUE,CURRENT_TIMESTAMP)")) {
            stmt.setString(1, upiId);
            stmt.setString(2, actor.username());
            stmt.setLong(3, linkedAccount);
            stmt.executeUpdate();
            return findProfile(upiId);
        } catch (SQLException e) {
            if (e.getSQLState() != null && e.getSQLState().startsWith("23"))
                throw new ValidationException("That simulated UPI ID (" + upiId + ") is already taken.");
            throw new BankException("Could not create UPI profile.", e);
        }
    }

    public List<UpiProfile> listProfiles(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view UPI profiles.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT * FROM upi_profile WHERE owner_username=? ORDER BY created_at DESC")) {
            stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<UpiProfile> out = new ArrayList<>();
                while (rows.next()) out.add(readProfile(rows));
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load UPI profiles.", e);
        }
    }

    public UpiTransaction sendMoney(String payerUpi, String payeeUpi, BigDecimal amount, String note,
                                    char[] pin, UserPrincipal actor, String idempotencyKey) {
        if (actor == null) throw new AuthorizationException("Sign in to send UPI payment.");
        pins.verifyPin(actor, pin);
        UpiProfile payer = findProfile(normalizeUpi(payerUpi));
        if (!payer.ownerUsername().equals(actor.username()))
            throw new AuthorizationException("You do not own the payer UPI ID.");
        UpiProfile payee = findProfile(normalizeUpi(payeeUpi));
        if (payer.upiId().equals(payee.upiId()))
            throw new ValidationException("Payer and payee UPI IDs must be different.");
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0)
            throw new ValidationException("UPI amount must be greater than zero.");
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_EVEN);
        String cleanNote = note == null ? "UPI Sim" : note.trim();
        TransactionRecord tx = banking.transfer(payer.linkedAccount(), payee.linkedAccount(), normalized,
                "UPI:" + payer.upiId() + "->" + payee.upiId() + (cleanNote.isEmpty() ? "" : " (" + cleanNote + ")"),
                actor, idempotencyKey);
        String id = UUID.randomUUID().toString();
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "INSERT INTO upi_transaction(upi_tx_id,payer_upi,payee_upi,amount,note,tx_kind,status,bank_tx_id,created_at) " +
                             "VALUES(?,?,?,?,?,'PAY','SUCCESS',?,CURRENT_TIMESTAMP)")) {
            stmt.setString(1, id);
            stmt.setString(2, payer.upiId());
            stmt.setString(3, payee.upiId());
            stmt.setBigDecimal(4, normalized);
            stmt.setString(5, cleanNote);
            stmt.setString(6, tx.id());
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new BankException("Could not record UPI transaction.", e);
        }
        if (notifications != null) {
            notifications.notify(actor.username(), "TRANSACTION", "UPI Payment Sent",
                    "Sent " + normalized + " to " + payee.upiId() + ".");
            notifications.notify(payee.ownerUsername(), "TRANSACTION", "UPI Payment Received",
                    "Received " + normalized + " from " + payer.upiId() + ".");
        }
        return findTx(id);
    }

    public UpiTransaction requestMoney(String myPayeeUpi, String fromPayerUpi, BigDecimal amount, String note, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to request money via UPI.");
        UpiProfile payee = findProfile(normalizeUpi(myPayeeUpi));
        if (!payee.ownerUsername().equals(actor.username()))
            throw new AuthorizationException("You do not own the receiving UPI ID.");
        UpiProfile payer = findProfile(normalizeUpi(fromPayerUpi));
        if (payer.upiId().equals(payee.upiId()))
            throw new ValidationException("Cannot request money from the same UPI ID.");
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0)
            throw new ValidationException("Request amount must be greater than zero.");
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_EVEN);
        String id = UUID.randomUUID().toString();
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "INSERT INTO upi_transaction(upi_tx_id,payer_upi,payee_upi,amount,note,tx_kind,status,created_at) " +
                             "VALUES(?,?,?,?,?,'COLLECT_REQUEST','PENDING',CURRENT_TIMESTAMP)")) {
            stmt.setString(1, id);
            stmt.setString(2, payer.upiId());
            stmt.setString(3, payee.upiId());
            stmt.setBigDecimal(4, normalized);
            stmt.setString(5, note == null ? "Collect request" : note.trim());
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new BankException("Could not create UPI collect request.", e);
        }
        if (notifications != null) {
            notifications.notify(payer.ownerUsername(), "UPCOMING", "UPI Collect Request",
                    payee.upiId() + " requested " + normalized + " from " + payer.upiId() + ".");
        }
        return findTx(id);
    }

    public UpiTransaction respondCollectRequest(String upiTxId, boolean approve, char[] pin, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to respond to UPI collect request.");
        UpiTransaction req = findTx(upiTxId);
        if (!"PENDING".equals(req.status()) || !"COLLECT_REQUEST".equals(req.txKind()))
            throw new ValidationException("This UPI request is no longer pending.");
        UpiProfile payer = findProfile(req.payerUpi());
        if (!payer.ownerUsername().equals(actor.username()))
            throw new AuthorizationException("Only the payer can approve or decline this request.");
        if (!approve) {
            try (Connection connection = database.connection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "UPDATE upi_transaction SET status='DECLINED' WHERE upi_tx_id=? AND status='PENDING'")) {
                stmt.setString(1, req.id());
                if (stmt.executeUpdate() != 1) throw new ValidationException("This UPI request is no longer pending.");
            } catch (SQLException e) {
                throw new BankException("Could not decline UPI request.", e);
            }
            return findTx(req.id());
        }
        pins.verifyPin(actor, pin);
        UpiProfile payee = findProfile(req.payeeUpi());
        banking.transfer(payer.linkedAccount(), payee.linkedAccount(), req.amount(),
                "UPI Collect:" + payer.upiId() + "->" + payee.upiId(), actor, null, (connection, transactionId) -> {
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE upi_transaction SET status='SUCCESS',bank_tx_id=? WHERE upi_tx_id=? AND status='PENDING'")) {
                        update.setString(1, transactionId);
                        update.setString(2, req.id());
                        if (update.executeUpdate() != 1) throw new ValidationException("This UPI request is no longer pending.");
                    }
                });
        return findTx(req.id());
    }

    public List<UpiTransaction> listTransactions(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view UPI transactions.");
        String sql = actor.role() == Role.ADMIN
                ? "SELECT * FROM upi_transaction ORDER BY created_at DESC FETCH FIRST 200 ROWS ONLY"
                : "SELECT t.* FROM upi_transaction t WHERE EXISTS (" +
                  "SELECT 1 FROM upi_profile p WHERE p.owner_username=? AND (p.upi_id=t.payer_upi OR p.upi_id=t.payee_upi)) " +
                  "ORDER BY t.created_at DESC FETCH FIRST 200 ROWS ONLY";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            if (actor.role() != Role.ADMIN) stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<UpiTransaction> out = new ArrayList<>();
                while (rows.next()) out.add(readTx(rows));
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load UPI history.", e);
        }
    }

    public String qrPayload(String upiId) {
        UpiProfile profile = findProfile(normalizeUpi(upiId));
        return "upi://pay?pa=" + profile.upiId() + "&pn=" + profile.ownerUsername() + "&cu=INR&mode=SIMULATOR";
    }

    private String normalizeUpi(String upi) {
        if (upi == null || upi.isBlank()) throw new ValidationException("UPI ID is required.");
        String trimmed = upi.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains("@") ? trimmed : trimmed + "@simbank";
    }

    private UpiProfile findProfile(String upiId) {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM upi_profile WHERE upi_id=?")) {
            stmt.setString(1, upiId);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Simulated UPI ID '" + upiId + "' was not found.");
                return readProfile(row);
            }
        } catch (SQLException e) {
            throw new BankException("Could not look up UPI profile.", e);
        }
    }

    private UpiTransaction findTx(String id) {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM upi_transaction WHERE upi_tx_id=?")) {
            stmt.setString(1, id);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("UPI transaction not found.");
                return readTx(row);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load UPI transaction.", e);
        }
    }

    private UpiProfile readProfile(ResultSet r) throws SQLException {
        return new UpiProfile(r.getString("upi_id"), r.getString("owner_username"), r.getLong("linked_account"),
                r.getBoolean("active"), r.getTimestamp("created_at").toInstant());
    }

    private UpiTransaction readTx(ResultSet r) throws SQLException {
        return new UpiTransaction(r.getString("upi_tx_id"), r.getString("payer_upi"), r.getString("payee_upi"),
                r.getBigDecimal("amount"), r.getString("note"), r.getString("tx_kind"),
                r.getString("status"), r.getString("bank_tx_id"), r.getTimestamp("created_at").toInstant());
    }
}
