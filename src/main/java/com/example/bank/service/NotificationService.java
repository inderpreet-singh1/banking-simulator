package com.example.bank.service;

import com.example.bank.db.Database;
import com.example.bank.exception.AuthorizationException;
import com.example.bank.exception.BankException;
import com.example.bank.model.AppNotification;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class NotificationService {
    private final Database database;

    public NotificationService(Database database) {
        this.database = java.util.Objects.requireNonNull(database);
    }

    public void notify(String username, String category, String title, String message) {
        if (username == null || username.isBlank()) return;
        String cleanUser = username.trim().toLowerCase(java.util.Locale.ROOT);
        try (Connection connection = database.connection()) {
            if (!isCategoryEnabled(connection, cleanUser, category)) return;
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO app_notification(notification_id,username,category,title,message,is_read,created_at) VALUES(?,?,?,?,?,FALSE,?)")) {
                stmt.setString(1, UUID.randomUUID().toString());
                stmt.setString(2, cleanUser);
                stmt.setString(3, truncate(category, 24));
                stmt.setString(4, truncate(title, 100));
                stmt.setString(5, truncate(message, 400));
                stmt.setTimestamp(6, Timestamp.from(Instant.now()));
                stmt.executeUpdate();
            }
        } catch (SQLException ignored) {
            // Notifications should never abort a committed financial transaction.
        }
    }

    private boolean isCategoryEnabled(Connection connection, String username, String category) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT notify_transactions,notify_security,notify_upcoming FROM user_profile WHERE username=?")) {
            stmt.setString(1, username);
            try (ResultSet row = stmt.executeQuery()) {
                if (!row.next()) return true;
                if ("SECURITY".equalsIgnoreCase(category)) return row.getBoolean("notify_security");
                if ("UPCOMING".equalsIgnoreCase(category)) return row.getBoolean("notify_upcoming");
                return row.getBoolean("notify_transactions");
            }
        }
    }

    public List<AppNotification> list(UserPrincipal user, boolean unreadOnly, int limit) {
        if (user == null) throw new AuthorizationException("Sign in to view notifications.");
        int bounded = Math.max(1, Math.min(limit, 200));
        String sql = "SELECT * FROM app_notification WHERE username=?"
                + (unreadOnly ? " AND is_read=FALSE" : "")
                + " ORDER BY created_at DESC FETCH FIRST ? ROWS ONLY";
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, user.username());
            stmt.setInt(2, bounded);
            try (ResultSet rows = stmt.executeQuery()) {
                List<AppNotification> result = new ArrayList<>();
                while (rows.next()) {
                    result.add(new AppNotification(
                            rows.getString("notification_id"),
                            rows.getString("username"),
                            rows.getString("category"),
                            rows.getString("title"),
                            rows.getString("message"),
                            rows.getBoolean("is_read"),
                            rows.getTimestamp("created_at").toInstant()
                    ));
                }
                return List.copyOf(result);
            }
        } catch (SQLException e) {
            throw new BankException("Could not load notifications.", e);
        }
    }

    public int unreadCount(UserPrincipal user) {
        if (user == null) return 0;
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT COUNT(*) FROM app_notification WHERE username=? AND is_read=FALSE")) {
            stmt.setString(1, user.username());
            try (ResultSet row = stmt.executeQuery()) {
                return row.next() ? row.getInt(1) : 0;
            }
        } catch (SQLException e) {
            return 0;
        }
    }

    public void markRead(String notificationId, UserPrincipal user) {
        if (user == null) throw new AuthorizationException("Sign in to update notifications.");
        if (notificationId == null || notificationId.isBlank()) return;
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "UPDATE app_notification SET is_read=TRUE WHERE notification_id=? AND username=?")) {
            stmt.setString(1, notificationId.trim());
            stmt.setString(2, user.username());
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new BankException("Could not update notification.", e);
        }
    }

    public void markAllRead(UserPrincipal user) {
        if (user == null) throw new AuthorizationException("Sign in to update notifications.");
        try (Connection connection = database.connection();
             PreparedStatement stmt = connection.prepareStatement(
                     "UPDATE app_notification SET is_read=TRUE WHERE username=? AND is_read=FALSE")) {
            stmt.setString(1, user.username());
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new BankException("Could not mark notifications as read.", e);
        }
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }
}
