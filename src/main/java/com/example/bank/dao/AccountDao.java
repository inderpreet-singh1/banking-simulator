package com.example.bank.dao;

import com.example.bank.model.*;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class AccountDao implements AccountRepository {
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * Generates a cryptographically secure, unique 12-digit account number (100000000000 - 999999999999)
     * with collision detection.
     */
    public static long generateUniqueAccountNumber(Connection connection) throws SQLException {
        for (int attempt = 0; attempt < 100; attempt++) {
            // Uniform 12-digit range: 100_000_000_000L to 999_999_999_999L
            long candidate = 100_000_000_000L + (Math.abs(RANDOM.nextLong()) % 900_000_000_000L);
            try (PreparedStatement check = connection.prepareStatement("SELECT 1 FROM bank_account WHERE account_no=?")) {
                check.setLong(1, candidate);
                try (ResultSet rs = check.executeQuery()) {
                    if (!rs.next()) {
                        return candidate;
                    }
                }
            }
        }
        throw new SQLException("Failed to generate unique 12-digit account number after 100 collision attempts.");
    }

    @Override public long insert(Connection connection, String owner, AccountType type, BigDecimal balance) throws SQLException {
        String cid = new UserDao().customerId(connection, owner);
        long accountNo = generateUniqueAccountNumber(connection);
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO bank_account(account_no,owner_username,account_type,balance,customer_id) VALUES(?,?,?,?,?)")) {
            statement.setLong(1, accountNo);
            statement.setString(2, owner);
            statement.setString(3, type.name());
            statement.setBigDecimal(4, balance);
            statement.setString(5, cid);
            statement.executeUpdate();
            return accountNo;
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
