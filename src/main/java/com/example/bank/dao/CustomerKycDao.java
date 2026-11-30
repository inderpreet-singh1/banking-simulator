package com.example.bank.dao;

import com.example.bank.model.CustomerKyc;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Random;

public final class CustomerKycDao {
    private static final Random RANDOM = new Random();

    public CustomerKyc find(Connection connection, String username) throws SQLException {
        if (username == null) return null;
        String sql = "SELECT * FROM customer_kyc WHERE username=?";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, username);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        }
    }

    public CustomerKyc find(com.example.bank.db.Database database, String username) {
        if (username == null || database == null) return null;
        try (Connection conn = database.connection()) {
            return find(conn, username);
        } catch (SQLException e) {
            return null;
        }
    }

    public CustomerKyc findByCustomerId(Connection connection, String customerId) throws SQLException {
        if (customerId == null) return null;
        String sql = "SELECT * FROM customer_kyc WHERE customer_id=?";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, customerId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        }
    }

    public CustomerKyc findByPan(Connection connection, String panNumber) throws SQLException {
        if (panNumber == null || panNumber.isBlank()) return null;
        String cleanPan = panNumber.trim().toUpperCase(Locale.ROOT);
        String sql = "SELECT * FROM customer_kyc WHERE pan_number=?";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, cleanPan);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        }
    }

    public boolean panExists(Connection connection, String panNumber, String excludeUsername) throws SQLException {
        if (panNumber == null || panNumber.isBlank()) return false;
        String cleanPan = panNumber.trim().toUpperCase(Locale.ROOT);
        String sql = excludeUsername == null
                ? "SELECT 1 FROM customer_kyc WHERE pan_number=?"
                : "SELECT 1 FROM customer_kyc WHERE pan_number=? AND username != ?";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, cleanPan);
            if (excludeUsername != null) {
                stmt.setString(2, excludeUsername);
            }
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    public void insert(Connection connection, CustomerKyc kyc) throws SQLException {
        String sql = "INSERT INTO customer_kyc(" +
                "customer_id, username, full_name, dob, email, mobile, mobile_verified, address, " +
                "has_form60, pan_number, pan_name, pan_status, ckyc_id, aadhaar_last4, aadhaar_consent, " +
                "aadhaar_status, kyc_mode, kyc_status, created_at, updated_at) " +
                "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, kyc.customerId());
            stmt.setString(2, kyc.username());
            stmt.setString(3, kyc.fullName());
            stmt.setDate(4, kyc.dob() == null ? null : Date.valueOf(kyc.dob()));
            stmt.setString(5, kyc.email());
            stmt.setString(6, kyc.mobile());
            stmt.setBoolean(7, kyc.mobileVerified());
            stmt.setString(8, kyc.address());
            stmt.setBoolean(9, kyc.hasForm60());
            stmt.setString(10, kyc.hasForm60() ? null : CustomerKyc.normalizePan(kyc.panNumber()));
            stmt.setString(11, kyc.panName());
            stmt.setString(12, kyc.panStatus() == null ? "UNVERIFIED" : kyc.panStatus());
            stmt.setString(13, kyc.ckycId());
            stmt.setString(14, kyc.aadhaarLast4());
            stmt.setBoolean(15, kyc.aadhaarConsent());
            stmt.setString(16, kyc.aadhaarStatus() == null ? "NOT_LINKED" : kyc.aadhaarStatus());
            stmt.setString(17, kyc.kycMode() == null ? "DEMO_SIMULATION" : kyc.kycMode());
            stmt.setString(18, kyc.kycStatus() == null ? "PENDING" : kyc.kycStatus());
            stmt.executeUpdate();
        }
    }

    public void update(Connection connection, CustomerKyc kyc) throws SQLException {
        String sql = "UPDATE customer_kyc SET " +
                "full_name=?, dob=?, email=?, mobile=?, mobile_verified=?, address=?, " +
                "has_form60=?, pan_number=?, pan_name=?, pan_status=?, ckyc_id=?, aadhaar_last4=?, " +
                "aadhaar_consent=?, aadhaar_status=?, kyc_mode=?, kyc_status=?, updated_at=CURRENT_TIMESTAMP " +
                "WHERE username=?";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, kyc.fullName());
            stmt.setDate(2, kyc.dob() == null ? null : Date.valueOf(kyc.dob()));
            stmt.setString(3, kyc.email());
            stmt.setString(4, kyc.mobile());
            stmt.setBoolean(5, kyc.mobileVerified());
            stmt.setString(6, kyc.address());
            stmt.setBoolean(7, kyc.hasForm60());
            stmt.setString(8, kyc.hasForm60() ? null : CustomerKyc.normalizePan(kyc.panNumber()));
            stmt.setString(9, kyc.panName());
            stmt.setString(10, kyc.panStatus() == null ? "UNVERIFIED" : kyc.panStatus());
            stmt.setString(11, kyc.ckycId());
            stmt.setString(12, kyc.aadhaarLast4());
            stmt.setBoolean(13, kyc.aadhaarConsent());
            stmt.setString(14, kyc.aadhaarStatus() == null ? "NOT_LINKED" : kyc.aadhaarStatus());
            stmt.setString(15, kyc.kycMode() == null ? "DEMO_SIMULATION" : kyc.kycMode());
            stmt.setString(16, kyc.kycStatus() == null ? "PENDING" : kyc.kycStatus());
            stmt.setString(17, kyc.username());
            stmt.executeUpdate();
        }
    }

    public String generateUniqueCustomerId(Connection connection) throws SQLException {
        for (int attempts = 0; attempts < 100; attempts++) {
            // Generate a 7-digit number between 1000000 and 9999999
            int num = 1000000 + RANDOM.nextInt(9000000);
            String candidate = "AVN" + num;
            try (PreparedStatement stmt = connection.prepareStatement("SELECT 1 FROM customer_kyc WHERE customer_id=?")) {
                stmt.setString(1, candidate);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (!rs.next()) {
                        return candidate;
                    }
                }
            }
        }
        return "AVN" + System.currentTimeMillis();
    }

    private CustomerKyc read(ResultSet rs) throws SQLException {
        Date dob = rs.getDate("dob");
        Timestamp createdAt = rs.getTimestamp("created_at");
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        return new CustomerKyc(
                rs.getString("customer_id"),
                rs.getString("username"),
                rs.getString("full_name"),
                dob == null ? null : dob.toLocalDate(),
                rs.getString("email"),
                rs.getString("mobile"),
                rs.getBoolean("mobile_verified"),
                rs.getString("address"),
                rs.getBoolean("has_form60"),
                rs.getString("pan_number"),
                rs.getString("pan_name"),
                rs.getString("pan_status"),
                rs.getString("ckyc_id"),
                rs.getString("aadhaar_last4"),
                rs.getBoolean("aadhaar_consent"),
                rs.getString("aadhaar_status"),
                rs.getString("kyc_mode"),
                rs.getString("kyc_status"),
                createdAt == null ? Instant.now() : createdAt.toInstant(),
                updatedAt == null ? Instant.now() : updatedAt.toInstant()
        );
    }
}
