package com.example.bank.dao;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;

/** Persists hashed, single-use password reset tokens. */
public final class PasswordResetDao {
    public void invalidate(Connection connection, String username, Instant now) throws SQLException {
        try (PreparedStatement cleanup = connection.prepareStatement(
                "DELETE FROM password_reset_token WHERE username=? AND (consumed_at IS NOT NULL OR expires_at<=?)")) {
            cleanup.setString(1, username);
            cleanup.setTimestamp(2, Timestamp.from(now));
            cleanup.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE password_reset_token SET consumed_at=? WHERE username=? AND consumed_at IS NULL")) {
            statement.setTimestamp(1, Timestamp.from(now));
            statement.setString(2, username);
            statement.executeUpdate();
        }
    }

    public void insert(Connection connection, String tokenHash, String username, String issuedBy,
                       Instant createdAt, Instant expiresAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO password_reset_token(token_hash,username,issued_by,created_at,expires_at) VALUES(?,?,?,?,?)")) {
            statement.setString(1, tokenHash);
            statement.setString(2, username);
            statement.setString(3, issuedBy);
            statement.setTimestamp(4, Timestamp.from(createdAt));
            statement.setTimestamp(5, Timestamp.from(expiresAt));
            statement.executeUpdate();
        }
    }

    public boolean consume(Connection connection, String tokenHash, String username, Instant now) throws SQLException {
        Timestamp expires;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT expires_at,consumed_at FROM password_reset_token WHERE token_hash=? AND username=? FOR UPDATE")) {
            statement.setString(1, tokenHash);
            statement.setString(2, username);
            try (ResultSet row = statement.executeQuery()) {
                if (!row.next() || row.getTimestamp("consumed_at") != null) return false;
                expires = row.getTimestamp("expires_at");
            }
        }
        if (!now.isBefore(expires.toInstant())) return false;
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE password_reset_token SET consumed_at=? WHERE token_hash=? AND consumed_at IS NULL")) {
            statement.setTimestamp(1, Timestamp.from(now));
            statement.setString(2, tokenHash);
            return statement.executeUpdate() == 1;
        }
    }
}
