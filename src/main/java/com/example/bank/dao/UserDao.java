package com.example.bank.dao;

import com.example.bank.model.Role;
import com.example.bank.model.UserProfile;
import java.util.ArrayList;
import java.util.List;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

public final class UserDao {
    public record UserRow(String username, String passwordHash, Role role, String customerId) {
        public UserRow(String username, String passwordHash, Role role) {
            this(username, passwordHash, role, null);
        }
    }

    public UserRow find(Connection connection, String username) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT username,password_hash,role,customer_id FROM app_user WHERE username=?")) {
            statement.setString(1, username);
            try (ResultSet row = statement.executeQuery()) {
                return row.next() ? new UserRow(row.getString("username"), row.getString("password_hash"), Role.valueOf(row.getString("role")), row.getString("customer_id")) : null;
            }
        }
    }

    public boolean exists(Connection connection, String username) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM app_user WHERE username=?")) {
            statement.setString(1, username);
            try (ResultSet row = statement.executeQuery()) { return row.next(); }
        }
    }

    public void insert(Connection connection, String username, String passwordHash, Role role) throws SQLException {
        insert(connection, username, passwordHash, role, null);
    }

    public String insert(Connection connection, String username, String passwordHash, Role role, String customerId) throws SQLException {
        String cid = customerId;
        if (cid == null || cid.isBlank()) {
            cid = new CustomerKycDao().generateUniqueCustomerId(connection);
        }
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO app_user(username,password_hash,role,customer_id) VALUES(?,?,?,?)")) {
            statement.setString(1, username);
            statement.setString(2, passwordHash);
            statement.setString(3, role.name());
            statement.setString(4, cid);
            statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "MERGE INTO user_profile(username,display_name) KEY(username) VALUES(?,?)")) {
            statement.setString(1, username);
            statement.setString(2, username);
            statement.executeUpdate();
        }
        try (PreparedStatement check = connection.prepareStatement("SELECT 1 FROM customer_kyc WHERE username=?")) {
            check.setString(1, username);
            try (ResultSet rs = check.executeQuery()) {
                if (!rs.next()) {
                    try (PreparedStatement insertKyc = connection.prepareStatement(
                            "INSERT INTO customer_kyc(customer_id,username,full_name,email,mobile,mobile_verified,has_form60,pan_status,kyc_mode,kyc_status) " +
                                    "VALUES(?,?,?,?,?,?,?,?,?,?)")) {
                        insertKyc.setString(1, cid);
                        insertKyc.setString(2, username);
                        insertKyc.setString(3, username);
                        insertKyc.setString(4, username + "@avenor.bank");
                        insertKyc.setString(5, "+91 9800000000");
                        insertKyc.setBoolean(6, false);
                        insertKyc.setBoolean(7, true);
                        insertKyc.setString(8, "UNVERIFIED");
                        insertKyc.setString(9, "DEMO_SIMULATION");
                        insertKyc.setString(10, "PENDING");
                        insertKyc.executeUpdate();
                    }
                }
            }
        }
        return cid;
    }

    public String customerId(Connection connection, String username) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT customer_id FROM app_user WHERE username=?")) {
            statement.setString(1, username);
            try (ResultSet row = statement.executeQuery()) {
                return row.next() ? row.getString(1) : null;
            }
        }
    }

    public String displayName(Connection connection, String username) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT display_name FROM user_profile WHERE username=?")) {
            statement.setString(1, username);
            try (ResultSet row = statement.executeQuery()) { return row.next() ? row.getString(1) : username; }
        }
    }

    public void updateDisplayName(Connection connection, String username, String displayName) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "MERGE INTO user_profile(username,display_name,updated_at) KEY(username) VALUES(?,?,CURRENT_TIMESTAMP)")) {
            statement.setString(1, username);
            statement.setString(2, displayName);
            statement.executeUpdate();
        }
    }

    public void updatePassword(Connection connection, String username, String passwordHash) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("UPDATE app_user SET password_hash=? WHERE username=?")) {
            statement.setString(1, passwordHash);
            statement.setString(2, username);
            if (statement.executeUpdate() != 1) throw new SQLException("User not found.");
        }
    }

    public void updateSeedCredentials(Connection connection, String username, String passwordHash, Role role) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("UPDATE app_user SET password_hash=?,role=? WHERE username=?")) {
            statement.setString(1, passwordHash);
            statement.setString(2, role.name());
            statement.setString(3, username);
            if (statement.executeUpdate() != 1) throw new SQLException("User not found.");
        }
    }

    public record CustomerSummary(String username, String displayName, String email, String mobile,
                                  Role role, java.time.Instant createdAt, long accountCount,
                                  java.math.BigDecimal totalBalance) { }

    public UserProfile profile(Connection connection, String username) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT username,display_name,email,mobile,address,notify_transactions,notify_security,notify_upcoming,updated_at " +
                        "FROM user_profile WHERE username=?")) {
            statement.setString(1, username);
            try (ResultSet row = statement.executeQuery()) {
                if (!row.next()) {
                    return new UserProfile(username, username, null, null, null, true, true, true, java.time.Instant.now());
                }
                var updated = row.getTimestamp("updated_at");
                return new UserProfile(
                        row.getString("username"),
                        row.getString("display_name"),
                        row.getString("email"),
                        row.getString("mobile"),
                        row.getString("address"),
                        row.getBoolean("notify_transactions"),
                        row.getBoolean("notify_security"),
                        row.getBoolean("notify_upcoming"),
                        updated == null ? java.time.Instant.now() : updated.toInstant()
                );
            }
        }
    }

    public void updateProfile(Connection connection, String username, String displayName, String email,
                              String mobile, String address, boolean notifyTx, boolean notifySec,
                              boolean notifyUpcoming) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "MERGE INTO user_profile(username,display_name,email,mobile,address,notify_transactions,notify_security,notify_upcoming,updated_at) " +
                        "KEY(username) VALUES(?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)")) {
            statement.setString(1, username);
            statement.setString(2, displayName);
            statement.setString(3, email);
            statement.setString(4, mobile);
            statement.setString(5, address);
            statement.setBoolean(6, notifyTx);
            statement.setBoolean(7, notifySec);
            statement.setBoolean(8, notifyUpcoming);
            statement.executeUpdate();
        }
    }

    public List<CustomerSummary> listCustomers(Connection connection, String query) throws SQLException {
        String q = query == null ? "" : query.trim().toLowerCase(java.util.Locale.ROOT);
        String sql = "SELECT u.username, COALESCE(p.display_name, u.username) AS display_name, p.email, p.mobile, u.role, u.created_at, " +
                "COUNT(a.account_no) AS acct_count, COALESCE(SUM(a.balance), 0) AS total_bal " +
                "FROM app_user u LEFT JOIN user_profile p ON p.username=u.username " +
                "LEFT JOIN bank_account a ON a.owner_username=u.username " +
                (q.isEmpty() ? "" : "WHERE LOWER(u.username) LIKE ? OR LOWER(COALESCE(p.display_name,'')) LIKE ? OR LOWER(COALESCE(p.email,'')) LIKE ? ") +
                "GROUP BY u.username, p.display_name, p.email, p.mobile, u.role, u.created_at ORDER BY u.created_at DESC";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (!q.isEmpty()) {
                String pattern = "%" + q + "%";
                statement.setString(1, pattern);
                statement.setString(2, pattern);
                statement.setString(3, pattern);
            }
            try (ResultSet rows = statement.executeQuery()) {
                List<CustomerSummary> out = new ArrayList<>();
                while (rows.next()) {
                    out.add(new CustomerSummary(
                            rows.getString("username"),
                            rows.getString("display_name"),
                            rows.getString("email"),
                            rows.getString("mobile"),
                            Role.valueOf(rows.getString("role")),
                            rows.getTimestamp("created_at").toInstant(),
                            rows.getLong("acct_count"),
                            rows.getBigDecimal("total_bal")
                    ));
                }
                return List.copyOf(out);
            }
        }
    }
}
