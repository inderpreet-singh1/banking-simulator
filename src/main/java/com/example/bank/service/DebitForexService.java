package com.example.bank.service;

import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.Role;
import com.example.bank.model.TransactionRecord;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Debit Card controls (masked, never exposing CVV) and Demonstration Forex conversion service. */
public final class DebitForexService {
    public record DebitCard(String id, String ownerUsername, long accountNo, String maskedNumber,
                            String status, BigDecimal dailyLimit, boolean onlineEnabled,
                            boolean internationalEnabled, Instant updatedAt) { }

    public record ForexRate(String currencyCode, String currencyName, BigDecimal rateToInr, Instant updatedAt) { }

    public record ForexTransaction(String id, String ownerUsername, long accountNo, String currencyCode,
                                   BigDecimal inrAmount, BigDecimal foreignAmount, BigDecimal rateApplied,
                                   String direction, String bankTxId, Instant createdAt) { }

    private final Database database;
    private final BankingService banking;
    private final PinService pins;
    private final NotificationService notifications;
    private final SecureRandom random = new SecureRandom();

    public DebitForexService(Database database, BankingService banking, PinService pins, NotificationService notifications) {
        this.database = java.util.Objects.requireNonNull(database);
        this.banking = java.util.Objects.requireNonNull(banking);
        this.pins = java.util.Objects.requireNonNull(pins);
        this.notifications = notifications;
    }

    public DebitCard issueOrGetCard(long accountNo, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to manage debit cards.");
        banking.getAccount(accountNo, actor);
        try (Connection connection = database.connection()) {
            try (PreparedStatement check = connection.prepareStatement(
                    "SELECT * FROM debit_card WHERE account_no=? AND owner_username=?")) {
                check.setLong(1, accountNo);
                check.setString(2, actor.username());
                try (ResultSet row = check.executeQuery()) {
                    if (row.next()) return readCard(row);
                }
            }
            String id = UUID.randomUUID().toString();
            String masked = "5241 XXXX XXXX " + String.format("%04d", 1000 + random.nextInt(9000));
            try (PreparedStatement ins = connection.prepareStatement(
                    "INSERT INTO debit_card(card_id,owner_username,account_no,masked_number,status,daily_limit," +
                            "online_enabled,international_enabled,updated_at) VALUES(?,?,?,?,'ACTIVE',50000.00,TRUE,FALSE,CURRENT_TIMESTAMP)")) {
                ins.setString(1, id);
                ins.setString(2, actor.username());
                ins.setLong(3, accountNo);
                ins.setString(4, masked);
                ins.executeUpdate();
            }
            return findCard(id, actor);
        } catch (SQLException e) {
            throw new BankException("Could not issue debit card.", e);
        }
    }

    public DebitCard updateCardControls(String cardId, String status, BigDecimal dailyLimit,
                                        boolean onlineEnabled, boolean internationalEnabled, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to update debit card controls.");
        DebitCard card = findCard(cardId, actor);
        String cleanStatus = status == null ? card.status() : status.trim().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("ACTIVE", "INACTIVE", "BLOCKED").contains(cleanStatus))
            throw new ValidationException("Debit card status must be ACTIVE, INACTIVE, or BLOCKED.");
        BigDecimal limit = dailyLimit == null ? card.dailyLimit() : dailyLimit.setScale(2, RoundingMode.HALF_EVEN);
        if (limit.compareTo(new BigDecimal("1000.00")) < 0 || limit.compareTo(new BigDecimal("200000.00")) > 0)
            throw new ValidationException("Daily debit card limit must be between 1000.00 and 200000.00.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "UPDATE debit_card SET status=?,daily_limit=?,online_enabled=?,international_enabled=?,updated_at=CURRENT_TIMESTAMP WHERE card_id=?")) {
            stmt.setString(1, cleanStatus);
            stmt.setBigDecimal(2, limit);
            stmt.setBoolean(3, onlineEnabled);
            stmt.setBoolean(4, internationalEnabled);
            stmt.setString(5, card.id());
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new BankException("Could not update debit card settings.", e);
        }
        if (notifications != null && !cleanStatus.equals(card.status())) {
            notifications.notify(card.ownerUsername(), "SECURITY", "Debit Card Status Updated",
                    "Debit card " + card.maskedNumber() + " status changed to " + cleanStatus + ".");
        }
        return findCard(card.id(), actor);
    }

    public List<DebitCard> listCards(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view debit cards.");
        String sql = actor.role() == Role.ADMIN
                ? "SELECT * FROM debit_card ORDER BY updated_at DESC"
                : "SELECT * FROM debit_card WHERE owner_username=? ORDER BY updated_at DESC";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            if (actor.role() != Role.ADMIN) stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<DebitCard> out = new ArrayList<>();
                while (rows.next()) out.add(readCard(rows));
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load debit cards.", e);
        }
    }

    public List<ForexRate> listRates() {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM forex_rate ORDER BY currency_code");
             ResultSet rows = stmt.executeQuery()) {
            List<ForexRate> out = new ArrayList<>();
            while (rows.next()) {
                out.add(new ForexRate(rows.getString("currency_code"), rows.getString("currency_name"),
                        rows.getBigDecimal("rate_to_inr"), rows.getTimestamp("updated_at").toInstant()));
            }
            return List.copyOf(out);
        } catch (SQLException e) {
            throw new BankException("Could not load forex rates.", e);
        }
    }

    public void updateRate(String currencyCode, BigDecimal rateToInr, UserPrincipal admin) {
        if (admin == null || admin.role() != Role.ADMIN)
            throw new AuthorizationException("Only administrators can configure exchange rates.");
        if (currencyCode == null || currencyCode.isBlank()) throw new ValidationException("Currency code is required.");
        if (rateToInr == null || rateToInr.compareTo(BigDecimal.ZERO) <= 0)
            throw new ValidationException("Exchange rate must be greater than zero.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "UPDATE forex_rate SET rate_to_inr=?,updated_at=CURRENT_TIMESTAMP WHERE currency_code=?")) {
            stmt.setBigDecimal(1, rateToInr.setScale(4, RoundingMode.HALF_EVEN));
            stmt.setString(2, currencyCode.trim().toUpperCase());
            if (stmt.executeUpdate() != 1) throw new ValidationException("Currency code not found.");
        } catch (SQLException e) {
            throw new BankException("Could not update forex rate.", e);
        }
    }

    public ForexTransaction executeForex(long accountNo, String currencyCode, BigDecimal foreignAmount,
                                         String direction, char[] pin, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to execute forex conversion.");
        pins.verifyPin(actor, pin);
        if (foreignAmount == null || foreignAmount.compareTo(BigDecimal.ZERO) <= 0)
            throw new ValidationException("Foreign currency amount must be greater than zero.");
        String dir = direction == null ? "" : direction.trim().toUpperCase(java.util.Locale.ROOT);
        if (!"BUY_FOREX".equals(dir) && !"SELL_FOREX".equals(dir))
            throw new ValidationException("Direction must be BUY_FOREX or SELL_FOREX.");
        ForexRate rate = findRate(currencyCode);
        BigDecimal fAmt = foreignAmount.setScale(2, RoundingMode.HALF_EVEN);
        BigDecimal inrAmt = fAmt.multiply(rate.rateToInr()).setScale(2, RoundingMode.HALF_EVEN);
        String id = UUID.randomUUID().toString();
        String description = "BUY_FOREX".equals(dir)
                ? "Forex Buy: " + fAmt + " " + rate.currencyCode() + " @ " + rate.rateToInr()
                : "Forex Sell: " + fAmt + " " + rate.currencyCode() + " @ " + rate.rateToInr();
        BankingService.AtomicMutation record = (connection, bankTxId) -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                     "INSERT INTO forex_transaction(forex_id,owner_username,account_no,currency_code,inr_amount," +
                             "foreign_amount,rate_applied,direction,bank_tx_id,created_at) VALUES(?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)")) {
            stmt.setString(1, id);
            stmt.setString(2, actor.username());
            stmt.setLong(3, accountNo);
            stmt.setString(4, rate.currencyCode());
            stmt.setBigDecimal(5, inrAmt);
            stmt.setBigDecimal(6, fAmt);
            stmt.setBigDecimal(7, rate.rateToInr());
            stmt.setString(8, dir);
            stmt.setString(9, bankTxId);
            stmt.executeUpdate();
            }
        };
        if ("BUY_FOREX".equals(dir))
            banking.withdraw(accountNo, inrAmt, description, actor, null, record);
        else banking.deposit(accountNo, inrAmt, description, actor, null, record);
        return findForexTx(id, actor);
    }

    public List<ForexTransaction> listForexTransactions(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view forex history.");
        String sql = actor.role() == Role.ADMIN
                ? "SELECT * FROM forex_transaction ORDER BY created_at DESC FETCH FIRST 200 ROWS ONLY"
                : "SELECT * FROM forex_transaction WHERE owner_username=? ORDER BY created_at DESC FETCH FIRST 200 ROWS ONLY";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            if (actor.role() != Role.ADMIN) stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<ForexTransaction> out = new ArrayList<>();
                while (rows.next()) out.add(readForex(rows));
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load forex history.", e);
        }
    }

    private ForexRate findRate(String code) {
        if (code == null || code.isBlank()) throw new ValidationException("Currency code is required.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM forex_rate WHERE currency_code=?")) {
            stmt.setString(1, code.trim().toUpperCase());
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Unsupported currency code.");
                return new ForexRate(row.getString("currency_code"), row.getString("currency_name"),
                        row.getBigDecimal("rate_to_inr"), row.getTimestamp("updated_at").toInstant());
            }
        } catch (SQLException e) {
            throw new BankException("Could not look up forex rate.", e);
        }
    }

    private DebitCard findCard(String cardId, UserPrincipal actor) {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM debit_card WHERE card_id=?")) {
            stmt.setString(1, cardId);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Debit card not found.");
                DebitCard c = readCard(row);
                if (actor.role() != Role.ADMIN && !c.ownerUsername().equals(actor.username()))
                    throw new AuthorizationException("You do not have access to this debit card.");
                return c;
            }
        } catch (SQLException e) {
            throw new BankException("Could not load debit card.", e);
        }
    }

    private ForexTransaction findForexTx(String id, UserPrincipal actor) {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM forex_transaction WHERE forex_id=?")) {
            stmt.setString(1, id);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) throw new ValidationException("Forex transaction not found.");
                ForexTransaction fx = readForex(row);
                if (actor.role() != Role.ADMIN && !fx.ownerUsername().equals(actor.username()))
                    throw new AuthorizationException("Access denied.");
                return fx;
            }
        } catch (SQLException e) {
            throw new BankException("Could not load forex transaction.", e);
        }
    }

    private DebitCard readCard(ResultSet r) throws SQLException {
        return new DebitCard(r.getString("card_id"), r.getString("owner_username"), r.getLong("account_no"),
                r.getString("masked_number"), r.getString("status"), r.getBigDecimal("daily_limit"),
                r.getBoolean("online_enabled"), r.getBoolean("international_enabled"),
                r.getTimestamp("updated_at").toInstant());
    }

    private ForexTransaction readForex(ResultSet r) throws SQLException {
        return new ForexTransaction(r.getString("forex_id"), r.getString("owner_username"), r.getLong("account_no"),
                r.getString("currency_code"), r.getBigDecimal("inr_amount"), r.getBigDecimal("foreign_amount"),
                r.getBigDecimal("rate_applied"), r.getString("direction"), r.getString("bank_tx_id"),
                r.getTimestamp("created_at").toInstant());
    }
}
