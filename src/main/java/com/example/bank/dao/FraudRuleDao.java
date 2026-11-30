package com.example.bank.dao;

import com.example.bank.model.FraudRuleConfig;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Stores fraud-rule enablement, risk weights, and administrative changes. */
public final class FraudRuleDao {
    private static final Map<String, Integer> DEFAULT_WEIGHTS = Map.of(
            "LARGE_AMOUNT", 40, "RAPID_ACTIVITY", 20,
            "REPEATED_FAILURES", 35, "WITHDRAWAL_PATTERN", 25);

    public void ensureDefaults(Connection connection) throws SQLException {
        for (var rule : DEFAULT_WEIGHTS.entrySet()) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO fraud_rule_config(rule_code,enabled,weight,updated_at) " +
                            "SELECT ?,TRUE,?,CURRENT_TIMESTAMP WHERE NOT EXISTS " +
                            "(SELECT 1 FROM fraud_rule_config WHERE rule_code=?)")) {
                statement.setString(1, rule.getKey());
                statement.setInt(2, rule.getValue());
                statement.setString(3, rule.getKey());
                statement.executeUpdate();
            }
        }
    }

    public List<FraudRuleConfig> list(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT * FROM fraud_rule_config ORDER BY rule_code"); ResultSet rows = statement.executeQuery()) {
            List<FraudRuleConfig> result = new ArrayList<>();
            while (rows.next()) result.add(read(rows));
            return List.copyOf(result);
        }
    }

    public void update(Connection connection, String code, boolean enabled, int weight,
                       String username, Instant now) throws SQLException {
        if (!DEFAULT_WEIGHTS.containsKey(code)) throw new IllegalArgumentException("Unknown fraud rule.");
        try (PreparedStatement lock = connection.prepareStatement(
                "SELECT rule_code FROM fraud_rule_config WHERE rule_code=? FOR UPDATE")) {
            lock.setString(1, code);
            try (ResultSet row = lock.executeQuery()) {
                if (!row.next()) throw new SQLException("Fraud rule configuration is missing: " + code);
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE fraud_rule_config SET enabled=?,weight=?,updated_by=?,updated_at=? WHERE rule_code=?")) {
            statement.setBoolean(1, enabled);
            statement.setInt(2, weight);
            statement.setString(3, username);
            statement.setTimestamp(4, Timestamp.from(now));
            statement.setString(5, code);
            statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO fraud_rule_audit(rule_code,enabled,weight,changed_by,changed_at) VALUES(?,?,?,?,?)")) {
            statement.setString(1, code);
            statement.setBoolean(2, enabled);
            statement.setInt(3, weight);
            statement.setString(4, username);
            statement.setTimestamp(5, Timestamp.from(now));
            statement.executeUpdate();
        }
    }

    private FraudRuleConfig read(ResultSet row) throws SQLException {
        Timestamp updatedAt = row.getTimestamp("updated_at");
        return new FraudRuleConfig(row.getString("rule_code"), row.getBoolean("enabled"),
                row.getInt("weight"), row.getString("updated_by"), updatedAt.toInstant());
    }
}
