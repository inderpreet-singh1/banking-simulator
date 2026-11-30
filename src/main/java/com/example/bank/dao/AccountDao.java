package com.example.bank.dao;

import com.example.bank.model.*;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class AccountDao implements AccountRepository {
    @Override public long insert(Connection connection, String owner, AccountType type, BigDecimal balance) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO bank_account(owner_username,account_type,balance) VALUES(?,?,?)", PreparedStatement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, owner);
            statement.setString(2, type.name());
            statement.setBigDecimal(3, balance);
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("Database did not return an account number.");
                return keys.getLong(1);
            }
        }
    }

    @Override public BankAccount find(Connection connection, long number, boolean lock) throws SQLException {
        String sql = "SELECT * FROM bank_account WHERE account_no=?" + (lock ? " FOR UPDATE" : "");
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, number);
            try (ResultSet row = statement.executeQuery()) { return row.next() ? read(row) : null; }
        }
    }

    @Override public List<BankAccount> list(Connection connection, String owner) throws SQLException {
        String sql = owner == null ? "SELECT * FROM bank_account ORDER BY account_no"
                : "SELECT * FROM bank_account WHERE owner_username=? ORDER BY account_no";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (owner != null) statement.setString(1, owner);
            try (ResultSet rows = statement.executeQuery()) {
                List<BankAccount> accounts = new ArrayList<>();
                while (rows.next()) accounts.add(read(rows));
                return List.copyOf(accounts);
            }
        }
    }

    @Override public List<AccountMetric> metrics(Connection connection, String owner) throws SQLException {
        String sql = "SELECT account_type,status,COUNT(*) AS total,COALESCE(SUM(balance),0) AS balance_total FROM bank_account" +
                (owner == null ? "" : " WHERE owner_username=?") + " GROUP BY account_type,status ORDER BY account_type,status";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (owner != null) statement.setString(1, owner);
            try (ResultSet rows = statement.executeQuery()) {
                List<AccountMetric> metrics = new ArrayList<>();
                while (rows.next()) metrics.add(new AccountMetric(AccountType.valueOf(rows.getString("account_type")),
                        AccountStatus.valueOf(rows.getString("status")), rows.getLong("total"), rows.getBigDecimal("balance_total")));
                return List.copyOf(metrics);
            }
        }
    }

    @Override public boolean userExists(Connection connection, String username) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM app_user WHERE username=?")) {
            statement.setString(1, username);
            try (ResultSet row = statement.executeQuery()) { return row.next(); }
        }
    }

    @Override public boolean owns(Connection connection, Long number, String owner) throws SQLException {
        if (number == null) return false;
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM bank_account WHERE account_no=? AND owner_username=?")) {
            statement.setLong(1, number);
            statement.setString(2, owner);
            try (ResultSet row = statement.executeQuery()) { return row.next(); }
        }
    }

    @Override public void updateBalance(Connection connection, long number, BigDecimal balance) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("UPDATE bank_account SET balance=? WHERE account_no=?")) {
            statement.setBigDecimal(1, balance);
            statement.setLong(2, number);
            if (statement.executeUpdate() != 1) throw new SQLException("Account disappeared while locked.");
        }
    }

    @Override public void updateStatus(Connection connection, long number, AccountStatus status) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("UPDATE bank_account SET status=? WHERE account_no=?")) {
            statement.setString(1, status.name());
            statement.setLong(2, number);
            if (statement.executeUpdate() != 1) throw new SQLException("Account disappeared while locked.");
        }
    }

    private BankAccount read(ResultSet row) throws SQLException {
        Instant created = row.getTimestamp("created_at").toInstant();
        return BankAccount.create(row.getLong("account_no"), row.getString("owner_username"),
                AccountType.valueOf(row.getString("account_type")), row.getBigDecimal("balance"),
                AccountStatus.valueOf(row.getString("status")), created);
    }
}
