package com.example.bank.dao;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** Persists security events without retaining attempted passwords or unknown usernames. */
public final class SecurityAuditDao {
    public record LoginState(int failures, Instant lockedUntil) {
        public boolean lockedAt(Instant now) { return lockedUntil != null && now.isBefore(lockedUntil); }
    }

    public LoginState state(Connection connection, String identityHash) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT failure_count,locked_until FROM auth_login_state WHERE identity_hash=?")) {
            statement.setString(1, identityHash);
            try (ResultSet row = statement.executeQuery()) {
                if (!row.next()) return new LoginState(0, null);
                var locked = row.getTimestamp("locked_until");
                return new LoginState(row.getInt("failure_count"), locked == null ? null : locked.toInstant());
            }
        }
    }

    public LoginState recordLogin(Connection connection, String username, String identityHash,
                                  boolean success, Instant now, int maxFailures, long lockMillis) throws SQLException {
        connection.setAutoCommit(false);
        try {
            try (PreparedStatement mutex = connection.prepareStatement("SELECT lock_id FROM auth_security_mutex WHERE lock_id=1 FOR UPDATE")) {
                try (ResultSet ignored = mutex.executeQuery()) { if (!ignored.next()) throw new SQLException("Missing auth lock row."); }
            }
            try (PreparedStatement ensure = connection.prepareStatement(
                    "INSERT INTO auth_login_state(identity_hash,failure_count,failure_started,locked_until,updated_at) " +
                            "SELECT ?,0,NULL,NULL,CURRENT_TIMESTAMP WHERE NOT EXISTS " +
                            "(SELECT 1 FROM auth_login_state WHERE identity_hash=?)")) {
                ensure.setString(1, identityHash);
                ensure.setString(2, identityHash);
                ensure.executeUpdate();
            }
            int failures;
            Instant lockedUntil;
            Instant failureStarted;
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT failure_count,failure_started,locked_until FROM auth_login_state WHERE identity_hash=? FOR UPDATE")) {
                select.setString(1, identityHash);
                try (ResultSet row = select.executeQuery()) {
                    row.next();
                    failures = row.getInt("failure_count");
                    var started = row.getTimestamp("failure_started");
                    failureStarted = started == null ? null : started.toInstant();
                    if (failureStarted == null || now.isAfter(failureStarted.plusMillis(lockMillis))) {
                        failures = 0;
                        failureStarted = null;
                    }
                    var locked = row.getTimestamp("locked_until");
                    lockedUntil = locked == null ? null : locked.toInstant();
                }
            }
            boolean blocked = lockedUntil != null && now.isBefore(lockedUntil);
            if (success && blocked) { success = false; blocked = true; }
            if (success) failureStarted = null;
            if (success) { failures = 0; lockedUntil = null; }
            else if (lockedUntil == null || !now.isBefore(lockedUntil)) {
                failures++;
                lockedUntil = failures >= maxFailures ? now.plusMillis(lockMillis) : null;
                if (failures == 1) failureStarted = now;
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE auth_login_state SET failure_count=?,failure_started=?,locked_until=?,updated_at=? WHERE identity_hash=?")) {
                update.setInt(1, failures);
                update.setTimestamp(2, failureStarted == null ? null : java.sql.Timestamp.from(failureStarted));
                update.setTimestamp(3, lockedUntil == null ? null : java.sql.Timestamp.from(lockedUntil));
                update.setTimestamp(4, java.sql.Timestamp.from(now));
                update.setString(5, identityHash);
                update.executeUpdate();
            }
            audit(connection, success ? "LOGIN_SUCCEEDED" : blocked ? "LOGIN_BLOCKED" : "LOGIN_FAILED",
                    username, identityHash, now);
            connection.commit();
            return new LoginState(failures, lockedUntil);
        } catch (SQLException | RuntimeException e) {
            try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
            throw e;
        } finally { connection.setAutoCommit(true); }
    }

    public void audit(Connection connection, String eventType, String username, Instant now) throws SQLException {
        audit(connection, eventType, username, identityHash(username), now);
    }

    private void audit(Connection connection, String eventType, String username, String identityHash, Instant now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO security_audit_event(event_type,username,identity_hash,created_at) VALUES(?,?,?,?)")) {
            statement.setString(1, eventType);
            statement.setString(2, username);
            statement.setString(3, identityHash);
            statement.setTimestamp(4, java.sql.Timestamp.from(now));
            statement.executeUpdate();
        }
    }

    public static String identityHash(String normalizedUsername) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(normalizedUsername.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 is unavailable", e); }
    }

    public record SecurityEvent(long id, String eventType, String username, Instant createdAt) { }

    public List<SecurityEvent> listEvents(Connection connection, String usernameFilter, String eventTypeFilter, int limit) throws SQLException {
        int bounded = Math.max(1, Math.min(limit, 500));
        StringBuilder sql = new StringBuilder("SELECT event_id,event_type,username,created_at FROM security_audit_event WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (usernameFilter != null && !usernameFilter.isBlank()) {
            sql.append(" AND LOWER(username) LIKE ?");
            params.add("%" + usernameFilter.trim().toLowerCase(java.util.Locale.ROOT) + "%");
        }
        if (eventTypeFilter != null && !eventTypeFilter.isBlank()) {
            sql.append(" AND event_type=?");
            params.add(eventTypeFilter.trim().toUpperCase(java.util.Locale.ROOT));
        }
        sql.append(" ORDER BY created_at DESC, event_id DESC FETCH FIRST ? ROWS ONLY");
        params.add(bounded);
        try (PreparedStatement stmt = connection.prepareStatement(sql.toString())) {
            for (int i = 0; i < params.size(); i++) stmt.setObject(i + 1, params.get(i));
            try (ResultSet rows = stmt.executeQuery()) {
                List<SecurityEvent> out = new ArrayList<>();
                while (rows.next()) {
                    out.add(new SecurityEvent(
                            rows.getLong("event_id"),
                            rows.getString("event_type"),
                            rows.getString("username"),
                            rows.getTimestamp("created_at").toInstant()
                    ));
                }
                return List.copyOf(out);
            }
        }
    }
}
