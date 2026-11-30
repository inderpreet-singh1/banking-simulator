package com.example.bank.dao;

import com.example.bank.model.Role;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

public final class UserDao {
    public record UserRow(String username, String passwordHash, Role role) { }

    public UserRow find(Connection connection, String username) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT username,password_hash,role FROM app_user WHERE username=?")) {
            statement.setString(1, username);
            try (ResultSet row = statement.executeQuery()) {
                return row.next() ? new UserRow(row.getString("username"), row.getString("password_hash"), Role.valueOf(row.getString("role"))) : null;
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
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO app_user(username,password_hash,role) VALUES(?,?,?)")) {
            statement.setString(1, username);
            statement.setString(2, passwordHash);
            statement.setString(3, role.name());
            statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO user_profile(username,display_name) VALUES(?,?)")) {
            statement.setString(1, username);
            statement.setString(2, username);
            statement.executeUpdate();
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
}
