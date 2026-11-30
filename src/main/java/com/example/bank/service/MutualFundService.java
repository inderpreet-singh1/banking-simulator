package com.example.bank.service;

import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.exception.ValidationException;
import com.example.bank.model.TransactionRecord;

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

/** Simulated Mutual Funds & SIP module with NAV-based units, redemptions, and portfolio analytics. */
public final class MutualFundService {
    public record MutualFund(String code, String name, String category, String riskLevel,
                             BigDecimal nav, BigDecimal oneYearReturn) { }

    public record FundHolding(String fundCode, String fundName, String category, BigDecimal units,
                              BigDecimal investedAmount, BigDecimal currentNav, BigDecimal currentValue,
                              BigDecimal profitLoss) { }

    public record FundTransaction(String id, String fundCode, long accountNo, String txType,
                                  BigDecimal amount, BigDecimal units, BigDecimal nav, String bankTxId, Instant createdAt) { }

    public record SipSchedule(String id, String fundCode, String fundName, long accountNo,
                              BigDecimal monthlyAmount, int durationMonths, int installmentsPaid,
                              String status, LocalDate nextRunDate) { }

    private final Database database;
    private final BankingService banking;
    private final PinService pins;
    private final NotificationService notifications;

    public MutualFundService(Database database, BankingService banking, PinService pins, NotificationService notifications) {
        this.database = java.util.Objects.requireNonNull(database);
        this.banking = java.util.Objects.requireNonNull(banking);
        this.pins = java.util.Objects.requireNonNull(pins);
        this.notifications = notifications;
    }

    public List<MutualFund> catalogue() {
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM mutual_fund ORDER BY category, fund_name");
             ResultSet rows = stmt.executeQuery()) {
            List<MutualFund> out = new ArrayList<>();
            while (rows.next()) {
                out.add(new MutualFund(rows.getString("fund_code"), rows.getString("fund_name"),
                        rows.getString("category"), rows.getString("risk_level"),
                        rows.getBigDecimal("nav"), rows.getBigDecimal("one_year_return")));
            }
            return List.copyOf(out);
        } catch (SQLException e) {
            throw new BankException("Could not load mutual fund catalogue.", e);
        }
    }

    public FundHolding buyUnits(long accountNo, String fundCode, BigDecimal amount, char[] pin, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to invest in mutual funds.");
        pins.verifyPin(actor, pin);
        if (amount == null || amount.compareTo(new BigDecimal("500.00")) < 0)
            throw new ValidationException("Minimum mutual fund investment is 500.00.");
        MutualFund fund = findFund(fundCode);
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_EVEN);
        BigDecimal units = normalized.divide(fund.nav(), 4, RoundingMode.HALF_EVEN);
        banking.withdraw(accountNo, normalized, "MF Buy: " + fund.code(), actor, null,
                (connection, txId) -> recordInvestment(connection, actor.username(), fund, accountNo, "BUY", normalized, units, txId));
        if (notifications != null) {
            notifications.notify(actor.username(), "TRANSACTION", "Mutual Fund Units Purchased",
                    "Invested " + normalized + " in " + fund.name() + " (" + units + " units).");
        }
        return holdingFor(actor.username(), fund.code());
    }

    public void redeemUnits(long accountNo, String fundCode, BigDecimal unitsToRedeem, char[] pin, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to redeem mutual fund units.");
        pins.verifyPin(actor, pin);
        if (unitsToRedeem == null || unitsToRedeem.compareTo(BigDecimal.ZERO) <= 0)
            throw new ValidationException("Units to redeem must be greater than zero.");
        MutualFund fund = findFund(fundCode);
        BigDecimal units = unitsToRedeem.setScale(4, RoundingMode.HALF_EVEN);
        BigDecimal payout = units.multiply(fund.nav()).setScale(2, RoundingMode.HALF_EVEN);
        banking.deposit(accountNo, payout, "MF Redeem: " + fund.code(), actor, null,
                (connection, txId) -> {
                BigDecimal heldUnits;
                BigDecimal investedAmount;
                try (PreparedStatement select = connection.prepareStatement(
                        "SELECT units,invested_amount FROM mf_holding WHERE owner_username=? AND fund_code=? FOR UPDATE")) {
                    select.setString(1, actor.username());
                    select.setString(2, fund.code());
                    try (ResultSet row = select.executeQuery()) {
                        if (!row.next()) throw new ValidationException("Insufficient units held in " + fund.name() + ".");
                        heldUnits = row.getBigDecimal("units");
                        investedAmount = row.getBigDecimal("invested_amount");
                    }
                }
                if (heldUnits.compareTo(units) < 0)
                    throw new ValidationException("Insufficient units held in " + fund.name() + ".");
                BigDecimal remainingUnits = heldUnits.subtract(units);
                BigDecimal proportion = remainingUnits.compareTo(BigDecimal.ZERO) == 0 ? BigDecimal.ZERO
                        : remainingUnits.divide(heldUnits, 6, RoundingMode.HALF_EVEN);
                BigDecimal remainingInvested = investedAmount.multiply(proportion).setScale(2, RoundingMode.HALF_EVEN);
                if (remainingUnits.compareTo(BigDecimal.ZERO) == 0) {
                    try (PreparedStatement del = connection.prepareStatement(
                            "DELETE FROM mf_holding WHERE owner_username=? AND fund_code=?")) {
                        del.setString(1, actor.username());
                        del.setString(2, fund.code());
                        del.executeUpdate();
                    }
                } else {
                    try (PreparedStatement upd = connection.prepareStatement(
                            "UPDATE mf_holding SET units=?,invested_amount=?,updated_at=CURRENT_TIMESTAMP WHERE owner_username=? AND fund_code=?")) {
                        upd.setBigDecimal(1, remainingUnits);
                        upd.setBigDecimal(2, remainingInvested);
                        upd.setString(3, actor.username());
                        upd.setString(4, fund.code());
                        upd.executeUpdate();
                    }
                }
                insertMfTx(connection, actor.username(), fund.code(), accountNo, "REDEEM", payout, units, fund.nav(), txId);
        });
    }

    public SipSchedule startSip(long accountNo, String fundCode, BigDecimal monthlyAmount, int durationMonths,
                                char[] pin, UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to start a SIP.");
        pins.verifyPin(actor, pin);
        if (monthlyAmount == null || monthlyAmount.compareTo(new BigDecimal("500.00")) < 0)
            throw new ValidationException("Minimum monthly SIP amount is 500.00.");
        if (durationMonths < 3 || durationMonths > 240)
            throw new ValidationException("SIP duration must be between 3 and 240 months.");
        MutualFund fund = findFund(fundCode);
        BigDecimal normalized = monthlyAmount.setScale(2, RoundingMode.HALF_EVEN);
        BigDecimal units = normalized.divide(fund.nav(), 4, RoundingMode.HALF_EVEN);
        String id = UUID.randomUUID().toString();
        banking.withdraw(accountNo, normalized, "SIP 1st Installment: " + fund.code(), actor, null,
                (connection, txId) -> {
            recordInvestment(connection, actor.username(), fund, accountNo, "SIP", normalized, units, txId);
            try (PreparedStatement stmt = connection.prepareStatement(
                     "INSERT INTO sip_schedule(sip_id,owner_username,fund_code,account_no,monthly_amount,duration_months," +
                             "installments_paid,status,next_run_date,created_at) VALUES(?,?,?,?,?,?,1,'ACTIVE',?,CURRENT_TIMESTAMP)")) {
            stmt.setString(1, id);
            stmt.setString(2, actor.username());
            stmt.setString(3, fund.code());
            stmt.setLong(4, accountNo);
            stmt.setBigDecimal(5, normalized);
            stmt.setInt(6, durationMonths);
            stmt.setDate(7, Date.valueOf(LocalDate.now().plusMonths(1)));
            stmt.executeUpdate();
            }
        });
        return listSips(actor).stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    public List<FundHolding> portfolio(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view mutual fund portfolio.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT h.fund_code,f.fund_name,f.category,h.units,h.invested_amount,f.nav " +
                             "FROM mf_holding h JOIN mutual_fund f ON f.fund_code=h.fund_code WHERE h.owner_username=? ORDER BY h.invested_amount DESC")) {
            stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<FundHolding> out = new ArrayList<>();
                while (rows.next()) {
                    BigDecimal units = rows.getBigDecimal("units");
                    BigDecimal invested = rows.getBigDecimal("invested_amount");
                    BigDecimal nav = rows.getBigDecimal("nav");
                    BigDecimal val = units.multiply(nav).setScale(2, RoundingMode.HALF_EVEN);
                    out.add(new FundHolding(rows.getString("fund_code"), rows.getString("fund_name"),
                            rows.getString("category"), units, invested, nav, val, val.subtract(invested)));
                }
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load mutual fund portfolio.", e);
        }
    }

    public List<SipSchedule> listSips(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view SIP schedules.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT s.*,f.fund_name FROM sip_schedule s JOIN mutual_fund f ON f.fund_code=s.fund_code " +
                             "WHERE s.owner_username=? ORDER BY s.created_at DESC")) {
            stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<SipSchedule> out = new ArrayList<>();
                while (rows.next()) {
                    out.add(new SipSchedule(rows.getString("sip_id"), rows.getString("fund_code"),
                            rows.getString("fund_name"), rows.getLong("account_no"),
                            rows.getBigDecimal("monthly_amount"), rows.getInt("duration_months"),
                            rows.getInt("installments_paid"), rows.getString("status"),
                            rows.getDate("next_run_date").toLocalDate()));
                }
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load SIP schedules.", e);
        }
    }

    public List<FundTransaction> history(UserPrincipal actor) {
        if (actor == null) throw new AuthorizationException("Sign in to view mutual fund history.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT * FROM mf_transaction WHERE owner_username=? ORDER BY created_at DESC FETCH FIRST 100 ROWS ONLY")) {
            stmt.setString(1, actor.username());
            try (ResultSet rows = stmt.executeQuery()) {
                List<FundTransaction> out = new ArrayList<>();
                while (rows.next()) {
                    out.add(new FundTransaction(rows.getString("mf_tx_id"), rows.getString("fund_code"),
                            rows.getLong("account_no"), rows.getString("tx_type"),
                            rows.getBigDecimal("amount"), rows.getBigDecimal("units"),
                            rows.getBigDecimal("nav"), rows.getString("bank_tx_id"),
                            rows.getTimestamp("created_at").toInstant()));
                }
                return List.copyOf(out);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load mutual fund history.", e);
        }
    }

    private void recordInvestment(Connection connection, String owner, MutualFund fund, long accountNo, String txType,
                                  BigDecimal amount, BigDecimal units, String bankTxId) throws SQLException {
        try (PreparedStatement upd = connection.prepareStatement(
                "MERGE INTO mf_holding(owner_username,fund_code,units,invested_amount,updated_at) " +
                        "KEY(owner_username,fund_code) VALUES(?,?, " +
                        "COALESCE((SELECT units FROM mf_holding WHERE owner_username=? AND fund_code=?),0)+?, " +
                        "COALESCE((SELECT invested_amount FROM mf_holding WHERE owner_username=? AND fund_code=?),0)+?, " +
                        "CURRENT_TIMESTAMP)")) {
            upd.setString(1, owner);
            upd.setString(2, fund.code());
            upd.setString(3, owner);
            upd.setString(4, fund.code());
            upd.setBigDecimal(5, units);
            upd.setString(6, owner);
            upd.setString(7, fund.code());
            upd.setBigDecimal(8, amount);
            upd.executeUpdate();
        }
        insertMfTx(connection, owner, fund.code(), accountNo, txType, amount, units, fund.nav(), bankTxId);
    }

    private void insertMfTx(Connection connection, String owner, String fundCode, long accountNo, String txType,
                            BigDecimal amount, BigDecimal units, BigDecimal nav, String bankTxId) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "INSERT INTO mf_transaction(mf_tx_id,owner_username,fund_code,account_no,tx_type,amount,units,nav,bank_tx_id,created_at) " +
                        "VALUES(?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)")) {
            stmt.setString(1, UUID.randomUUID().toString());
            stmt.setString(2, owner);
            stmt.setString(3, fundCode);
            stmt.setLong(4, accountNo);
            stmt.setString(5, txType);
            stmt.setBigDecimal(6, amount);
            stmt.setBigDecimal(7, units);
            stmt.setBigDecimal(8, nav);
            stmt.setString(9, bankTxId);
            stmt.executeUpdate();
        }
    }

    private MutualFund findFund(String code) {
        if (code == null || code.isBlank()) throw new ValidationException("Select a mutual fund.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement("SELECT * FROM mutual_fund WHERE fund_code=?")) {
            stmt.setString(1, code.trim());
            try (ResultSet r = stmt.executeQuery()) {
                if (!r.next()) throw new ValidationException("Mutual fund not found.");
                return new MutualFund(r.getString("fund_code"), r.getString("fund_name"),
                        r.getString("category"), r.getString("risk_level"),
                        r.getBigDecimal("nav"), r.getBigDecimal("one_year_return"));
            }
        } catch (SQLException e) {
            throw new BankException("Could not load mutual fund details.", e);
        }
    }

    private FundHolding holdingFor(String owner, String fundCode) {
        return portfolio(new UserPrincipal(owner, com.example.bank.model.Role.CUSTOMER)).stream()
                .filter(h -> h.fundCode().equals(fundCode)).findFirst().orElse(null);
    }
}
