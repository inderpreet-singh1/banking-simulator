package com.example.bank.dao;

import com.example.bank.model.FraudAlert;
import com.example.bank.model.FraudAlertStatus;
import com.example.bank.model.FraudAnalyticsSnapshot;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;

public final class FraudAlertDao {
    public void insertIfAbsent(Connection connection, FraudAlert alert) throws SQLException {
        String sql = "INSERT INTO fraud_alert(alert_id,transaction_id,actor_username,account_no,rule_code,severity,description,created_at,acknowledged,risk_score) VALUES(?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, alert.id());
            statement.setString(2, alert.transactionId());
            statement.setString(3, alert.actorUsername());
            if (alert.accountNumber() == null) statement.setNull(4, java.sql.Types.BIGINT);
            else statement.setLong(4, alert.accountNumber());
            statement.setString(5, alert.ruleCode());
            statement.setString(6, alert.severity());
            statement.setString(7, alert.description());
            statement.setTimestamp(8, Timestamp.from(alert.createdAt()));
            statement.setBoolean(9, alert.acknowledged());
            statement.setInt(10, alert.riskScore());
            try { statement.executeUpdate(); }
            catch (SQLException e) { if (!"23505".equals(e.getSQLState())) throw e; }
        }
    }

    public List<FraudAlert> recent(Connection connection, int limit) throws SQLException {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM fraud_alert ORDER BY CASE WHEN review_status='NEW' THEN 0 ELSE 1 END,created_at DESC FETCH FIRST ? ROWS ONLY")) {
            statement.setInt(1, safeLimit);
            try (ResultSet rows = statement.executeQuery()) {
                List<FraudAlert> alerts = new ArrayList<>();
                while (rows.next()) {
                    long account = rows.getLong("account_no");
                    Long accountNumber = rows.wasNull() ? null : account;
                    alerts.add(new FraudAlert(rows.getString("alert_id"), rows.getString("transaction_id"),
                            rows.getString("actor_username"), accountNumber, rows.getString("rule_code"),
                            rows.getString("severity"), rows.getString("description"),
                            rows.getTimestamp("created_at").toInstant(), rows.getBoolean("acknowledged"),
                            FraudAlertStatus.valueOf(rows.getString("review_status")), rows.getString("reviewed_by"),
                            rows.getTimestamp("reviewed_at") == null ? null : rows.getTimestamp("reviewed_at").toInstant(),
                            rows.getInt("risk_score")));
                }
                return List.copyOf(alerts);
            }
        }
    }

    public List<FraudAlert> search(Connection connection, String ruleCode, String reviewStatus, String query,
                                   LocalDate from, LocalDate through, int limit) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT * FROM fraud_alert WHERE 1=1");
        List<Object> parameters = new ArrayList<>();
        if (ruleCode != null && !ruleCode.isBlank()) { sql.append(" AND rule_code=?"); parameters.add(ruleCode); }
        if (reviewStatus != null && !reviewStatus.isBlank()) { sql.append(" AND review_status=?"); parameters.add(reviewStatus); }
        if (query != null && !query.isBlank()) {
            sql.append(" AND (LOWER(actor_username) LIKE ? OR LOWER(transaction_id) LIKE ? OR CAST(account_no AS VARCHAR) LIKE ?)");
            String pattern = "%" + query.trim().toLowerCase(java.util.Locale.ROOT) + "%";
            parameters.add(pattern); parameters.add(pattern); parameters.add(pattern);
        }
        if (from != null) { sql.append(" AND created_at>=?"); parameters.add(Timestamp.from(from.atStartOfDay(ZoneId.systemDefault()).toInstant())); }
        if (through != null) { sql.append(" AND created_at<?"); parameters.add(Timestamp.from(through.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant())); }
        sql.append(" ORDER BY CASE WHEN review_status='NEW' THEN 0 ELSE 1 END,created_at DESC FETCH FIRST ? ROWS ONLY");
        parameters.add(Math.max(1, Math.min(limit, 500)));
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            for (int index = 0; index < parameters.size(); index++) {
                Object value = parameters.get(index);
                if (value instanceof Timestamp timestamp) statement.setTimestamp(index + 1, timestamp);
                else if (value instanceof Integer integer) statement.setInt(index + 1, integer);
                else statement.setString(index + 1, value.toString());
            }
            try (ResultSet rows = statement.executeQuery()) {
                List<FraudAlert> result = new ArrayList<>();
                while (rows.next()) result.add(read(rows));
                return List.copyOf(result);
            }
        }
    }

    public FraudAnalyticsSnapshot analytics(Connection connection) throws SQLException {
        long total;
        long open;
        long highRisk;
        BigDecimal average;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COUNT(*),COALESCE(SUM(CASE WHEN review_status='NEW' THEN 1 ELSE 0 END),0)," +
                        "COALESCE(SUM(CASE WHEN risk_score>=60 THEN 1 ELSE 0 END),0),COALESCE(AVG(risk_score),0) FROM fraud_alert");
             ResultSet row = statement.executeQuery()) {
            row.next(); total = row.getLong(1); open = row.getLong(2); highRisk = row.getLong(3); average = row.getBigDecimal(4);
        }
        Map<String, Long> byRule = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement("SELECT rule_code,COUNT(*) FROM fraud_alert GROUP BY rule_code ORDER BY rule_code");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) byRule.put(rows.getString(1), rows.getLong(2));
        }
        Map<FraudAlertStatus, Long> byStatus = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement("SELECT review_status,COUNT(*) FROM fraud_alert GROUP BY review_status ORDER BY review_status");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) byStatus.put(FraudAlertStatus.valueOf(rows.getString(1)), rows.getLong(2));
        }
        return new FraudAnalyticsSnapshot(total, open, highRisk, average, Map.copyOf(byRule), Map.copyOf(byStatus));
    }

    public FraudAlertStatus review(Connection connection, String id, FraudAlertStatus next,
                                   String reviewer, String notes, Instant at) throws SQLException {
        FraudAlertStatus previous;
        try (PreparedStatement select = connection.prepareStatement("SELECT review_status FROM fraud_alert WHERE alert_id=? FOR UPDATE")) {
            select.setString(1, id);
            try (ResultSet row = select.executeQuery()) {
                if (!row.next()) return null;
                previous = FraudAlertStatus.valueOf(row.getString(1));
            }
        }
        try (PreparedStatement update = connection.prepareStatement("UPDATE fraud_alert SET review_status=?,reviewed_by=?,reviewed_at=?,acknowledged=? WHERE alert_id=?")) {
            update.setString(1, next.name());
            update.setString(2, reviewer);
            update.setTimestamp(3, Timestamp.from(at));
            update.setBoolean(4, next != FraudAlertStatus.NEW);
            update.setString(5, id);
            update.executeUpdate();
        }
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO fraud_alert_review(alert_id,previous_status,new_status,reviewer_username,notes,reviewed_at) VALUES(?,?,?,?,?,?)")) {
            insert.setString(1, id);
            insert.setString(2, previous.name());
            insert.setString(3, next.name());
            insert.setString(4, reviewer);
            insert.setString(5, notes);
            insert.setTimestamp(6, Timestamp.from(at));
            insert.executeUpdate();
        }
        return previous;
    }

    public FraudAlert find(Connection connection, String id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM fraud_alert WHERE alert_id=?")) {
            statement.setString(1, id);
            try (ResultSet row = statement.executeQuery()) { return row.next() ? read(row) : null; }
        }
    }

    private FraudAlert read(ResultSet row) throws SQLException {
        long account = row.getLong("account_no");
        Long accountNumber = row.wasNull() ? null : account;
        Timestamp reviewedAt = row.getTimestamp("reviewed_at");
        return new FraudAlert(row.getString("alert_id"), row.getString("transaction_id"),
                row.getString("actor_username"), accountNumber, row.getString("rule_code"),
                row.getString("severity"), row.getString("description"), row.getTimestamp("created_at").toInstant(),
                row.getBoolean("acknowledged"), FraudAlertStatus.valueOf(row.getString("review_status")),
                row.getString("reviewed_by"), reviewedAt == null ? null : reviewedAt.toInstant(), row.getInt("risk_score"));
    }
}
