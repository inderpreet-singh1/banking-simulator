package com.example.bank.service;

import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.Beneficiary;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class BeneficiaryService {
    public record RecipientInfo(long accountNumber, String displayName, String accountType, String status) { }

    private final Database database;

    public BeneficiaryService(Database database) {
        this.database = java.util.Objects.requireNonNull(database);
    }

    public RecipientInfo verifyRecipient(long accountNumber, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to verify recipients.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT a.account_no,a.account_type,a.status,COALESCE(p.display_name,a.owner_username) AS holder_name " +
                             "FROM bank_account a LEFT JOIN user_profile p ON p.username=a.owner_username WHERE a.account_no=?")) {
            stmt.setLong(1, accountNumber);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Account " + accountNumber + " was not found.");
                String status = row.getString("status");
                if (!"ACTIVE".equals(status)) {
                    throw new ValidationException("Recipient account " + accountNumber + " is not active (" + status.toLowerCase(Locale.ROOT) + ").");
                }
                return new RecipientInfo(row.getLong("account_no"), row.getString("holder_name"),
                        row.getString("account_type"), status);
            }
        } catch (SQLException e) {
            throw new BankException("Could not verify recipient account.", e);
        }
    }

    public Beneficiary add(long accountNumber, String nickname, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to manage beneficiaries.");
        String cleanNick = nickname == null ? "" : nickname.trim();
        if (cleanNick.isEmpty() || cleanNick.length() > 80 || cleanNick.chars().anyMatch(Character::isISOControl)) {
            throw new ValidationException("Beneficiary nickname must be 1–80 printable characters.");
        }
        RecipientInfo info = verifyRecipient(accountNumber, actor);
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "INSERT INTO beneficiary(owner_username,account_no,recipient_name,nickname) VALUES(?,?,?,?)",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            stmt.setString(1, actor.username());
            stmt.setLong(2, accountNumber);
            stmt.setString(3, info.displayName());
            stmt.setString(4, cleanNick);
            stmt.executeUpdate();
            try (ResultSet keys = stmt.getGeneratedKeys()) {
                keys.next();
                long id = keys.getLong(1);
                return findById(connection, id, actor.username());
            }
        } catch (SQLException e) {
            if (e.getSQLState() != null && e.getSQLState().startsWith("23")) {
                throw new ValidationException("This account is already saved in your beneficiaries.");
            }
            throw new BankException("Could not save beneficiary.", e);
        }
    }

    public List<Beneficiary> list(UserPrincipal actor, String searchQuery) {
        if (actor == null) throw new AuthorizationException("Sign in to view beneficiaries.");
        String q = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
        String sql = "SELECT * FROM beneficiary WHERE owner_username=?"
                + (q.isEmpty() ? "" : " AND (LOWER(nickname) LIKE ? OR LOWER(recipient_name) LIKE ? OR CAST(account_no AS VARCHAR(30)) LIKE ?)")
                + " ORDER BY is_favorite DESC, is_active DESC, last_used_at DESC NULLS LAST, nickname ASC, beneficiary_id DESC";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, actor.username());
            if (!q.isEmpty()) {
                String pattern = "%" + q + "%";
                stmt.setString(2, pattern);
                stmt.setString(3, pattern);
                stmt.setString(4, pattern);
            }
            try (ResultSet rows = stmt.executeQuery()) {
                List<Beneficiary> out = new ArrayList<>();
                while (rows.next()) out.add(read(rows));
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load beneficiaries.", e);
        }
    }

    public void updateNickname(long beneficiaryId, String nickname, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to update beneficiaries.");
        String cleanNick = nickname == null ? "" : nickname.trim();
        if (cleanNick.isEmpty() || cleanNick.length() > 80 || cleanNick.chars().anyMatch(Character::isISOControl)) {
            throw new ValidationException("Beneficiary nickname must be 1–80 printable characters.");
        }
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "UPDATE beneficiary SET nickname=? WHERE beneficiary_id=? AND owner_username=?")) {
            stmt.setString(1, cleanNick);
            stmt.setLong(2, beneficiaryId);
            stmt.setString(3, actor.username());
            if (stmt.executeUpdate() != 1) throw new ValidationException("Beneficiary not found.");
        } catch (SQLException e) {
            throw new BankException("Could not update beneficiary.", e);
        }
    }

    public void delete(long beneficiaryId, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to delete beneficiaries.");
        try (Connection connection = database.connection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement cancel = connection.prepareStatement(
                        "UPDATE scheduled_transfer SET status='FAILED',last_error='Beneficiary removed',updated_at=CURRENT_TIMESTAMP " +
                                "WHERE beneficiary_id=? AND owner_username=? AND status IN ('SCHEDULED','ACTIVE','PAUSED')")) {
                    cancel.setLong(1, beneficiaryId); cancel.setString(2, actor.username()); cancel.executeUpdate();
                }
                try (PreparedStatement stmt = connection.prepareStatement(
                        "DELETE FROM beneficiary WHERE beneficiary_id=? AND owner_username=?")) {
                    stmt.setLong(1, beneficiaryId);
                    stmt.setString(2, actor.username());
                    if (stmt.executeUpdate() != 1) throw new ValidationException("Beneficiary not found.");
                }
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try { connection.rollback(); } catch (SQLException rb) { e.addSuppressed(rb); }
                throw e;
            }
        } catch (SQLException e) {
            throw new BankException("Could not delete beneficiary.", e);
        }
    }

    public void setFavorite(long beneficiaryId, boolean favorite, UserPrincipal actor) {
        updateOwned(beneficiaryId, actor, "UPDATE beneficiary SET is_favorite=? WHERE beneficiary_id=? AND owner_username=?", favorite, null);
    }

    public void setActive(long beneficiaryId, boolean active, UserPrincipal actor) {
        updateOwned(beneficiaryId, actor, "UPDATE beneficiary SET is_active=? WHERE beneficiary_id=? AND owner_username=?", active, null);
    }

    public void setDailyLimit(long beneficiaryId, BigDecimal limit, UserPrincipal actor) {
        if (limit == null || limit.compareTo(BigDecimal.ONE) < 0 || limit.compareTo(new BigDecimal("10000000.00")) > 0)
            throw new ValidationException("Beneficiary daily limit must be between 1.00 and 10000000.00.");
        updateOwned(beneficiaryId, actor, "UPDATE beneficiary SET daily_limit=? WHERE beneficiary_id=? AND owner_username=?", null,
                limit.setScale(2, java.math.RoundingMode.HALF_EVEN));
    }

    private void updateOwned(long id, UserPrincipal actor, String sql, Boolean flag, BigDecimal amount) {
        if (actor == null) throw new AuthorizationException("Sign in to manage beneficiaries.");
        try (Connection connection = database.connection(); PreparedStatement stmt = connection.prepareStatement(sql)) {
            if (amount != null) stmt.setBigDecimal(1, amount); else stmt.setBoolean(1, Boolean.TRUE.equals(flag));
            stmt.setLong(2, id);
            stmt.setString(3, actor.username());
            if (stmt.executeUpdate() != 1) throw new ValidationException("Beneficiary not found.");
        } catch (SQLException e) { throw new BankException("Could not update beneficiary controls.", e); }
    }

    private Beneficiary findById(Connection connection, long id, String owner) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT * FROM beneficiary WHERE beneficiary_id=? AND owner_username=?")) {
            stmt.setLong(1, id);
            stmt.setString(2, owner);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Beneficiary not found.");
                return read(row);
            }
        }
    }

    private Beneficiary read(ResultSet row) throws SQLException {
        return new Beneficiary(
                row.getLong("beneficiary_id"),
                row.getString("owner_username"),
                row.getLong("account_no"),
                row.getString("recipient_name"),
                row.getString("nickname"),
                row.getBoolean("is_favorite"),
                row.getBoolean("is_active"),
                row.getBigDecimal("daily_limit"),
                row.getTimestamp("last_used_at") == null ? null : row.getTimestamp("last_used_at").toInstant(),
                row.getTimestamp("created_at").toInstant()
        );
    }
}
