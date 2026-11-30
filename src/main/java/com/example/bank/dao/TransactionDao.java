package com.example.bank.dao;

import com.example.bank.model.*;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;

public final class TransactionDao {
    public void insert(Connection connection, TransactionRecord transaction) throws SQLException {
        insert(connection, transaction, null, null);
    }

    public void insert(Connection connection, TransactionRecord transaction, String idempotencyKey,
                       String requestFingerprint) throws SQLException {
        String sql = "INSERT INTO bank_transaction(transaction_id,transaction_type,source_account,destination_account,amount,status,failure_reason,details,actor_username,created_at,idempotency_key,request_fingerprint) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, transaction.id());
            statement.setString(2, transaction.type().name());
            if (transaction.sourceAccount() == null) statement.setNull(3, java.sql.Types.BIGINT); else statement.setLong(3, transaction.sourceAccount());
            if (transaction.destinationAccount() == null) statement.setNull(4, java.sql.Types.BIGINT); else statement.setLong(4, transaction.destinationAccount());
            statement.setBigDecimal(5, transaction.amount());
            statement.setString(6, transaction.status().name());
            statement.setString(7, transaction.failureReason());
            statement.setString(8, transaction.details());
            statement.setString(9, transaction.actorUsername());
            statement.setTimestamp(10, Timestamp.from(transaction.createdAt()));
            statement.setString(11, idempotencyKey);
            statement.setString(12, requestFingerprint);
            statement.executeUpdate();
        }
    }

    public IdempotentRecord findByIdempotencyKey(Connection connection, String key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM bank_transaction WHERE idempotency_key=?")) {
            statement.setString(1, key);
            try (ResultSet row = statement.executeQuery()) {
                return row.next() ? new IdempotentRecord(read(row), row.getString("request_fingerprint")) : null;
            }
        }
    }

    public List<TransactionRecord> statement(Connection connection, Long accountNumber, LocalDate from,
                                               LocalDate through, TransactionStatus status, String ownerOrNull) throws SQLException {
        Filter filter = filter(accountNumber, from, through, status, ownerOrNull);
        String sql = "SELECT t.* FROM bank_transaction t" + filter.where + " ORDER BY t.created_at DESC, t.transaction_id";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, filter.parameters);
            try (ResultSet rows = statement.executeQuery()) {
                List<TransactionRecord> records = new ArrayList<>();
                while (rows.next()) records.add(read(rows));
                return List.copyOf(records);
            }
        }
    }

    public TransactionPage statementPage(Connection connection, Long accountNumber, LocalDate from, LocalDate through,
                                         TransactionStatus status, String ownerOrNull, int page, int pageSize) throws SQLException {
        Filter filter = filter(accountNumber, from, through, status, ownerOrNull);
        long total;
        try (PreparedStatement count = connection.prepareStatement("SELECT COUNT(*) FROM bank_transaction t" + filter.where)) {
            bind(count, filter.parameters);
            try (ResultSet row = count.executeQuery()) { row.next(); total = row.getLong(1); }
        }
        long offset = Math.multiplyExact((long) page, pageSize);
        String sql = "SELECT t.* FROM bank_transaction t" + filter.where +
                " ORDER BY t.created_at DESC, t.transaction_id OFFSET ? ROWS FETCH NEXT ? ROWS ONLY";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, filter.parameters);
            statement.setLong(filter.parameters.size() + 1, offset);
            statement.setInt(filter.parameters.size() + 2, pageSize);
            try (ResultSet rows = statement.executeQuery()) {
                List<TransactionRecord> records = new ArrayList<>();
                while (rows.next()) records.add(read(rows));
                long pages = total == 0 ? 0 : (total + pageSize - 1) / pageSize;
                return new TransactionPage(records, page, pageSize, total, pages);
            }
        }
    }

    private Filter filter(Long accountNumber, LocalDate from, LocalDate through,
                          TransactionStatus status, String ownerOrNull) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> parameters = new ArrayList<>();
        if (accountNumber != null) {
            where.append(" AND (t.source_account=? OR t.destination_account=?)");
            parameters.add(accountNumber); parameters.add(accountNumber);
        }
        if (from != null) { where.append(" AND t.created_at>=?"); parameters.add(Timestamp.valueOf(from.atStartOfDay())); }
        if (through != null) { where.append(" AND t.created_at<?"); parameters.add(Timestamp.valueOf(through.plusDays(1).atStartOfDay())); }
        if (status != null) { where.append(" AND t.status=?"); parameters.add(status.name()); }
        if (ownerOrNull != null) {
            where.append(" AND (t.actor_username=? OR (t.status='SUCCESS' AND EXISTS (SELECT 1 FROM bank_account a WHERE (a.account_no=t.source_account OR a.account_no=t.destination_account) AND a.owner_username=?)))");
            parameters.add(ownerOrNull);
            parameters.add(ownerOrNull);
        }
        return new Filter(where.toString(), parameters);
    }

    private void bind(PreparedStatement statement, List<Object> parameters) throws SQLException {
        for (int i = 0; i < parameters.size(); i++) statement.setObject(i + 1, parameters.get(i));
    }

    private record Filter(String where, List<Object> parameters) { }

    public TransactionRecord find(Connection connection, String id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM bank_transaction WHERE transaction_id=?")) {
            statement.setString(1, id);
            try (ResultSet row = statement.executeQuery()) { return row.next() ? read(row) : null; }
        }
    }

    public TransactionRecord findForUpdate(Connection connection, String id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT * FROM bank_transaction WHERE transaction_id=? FOR UPDATE")) {
            statement.setString(1, id);
            try (ResultSet row = statement.executeQuery()) { return row.next() ? read(row) : null; }
        }
    }

    public boolean hasSuccessfulReversal(Connection connection, String originalTransactionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM bank_transaction WHERE transaction_type='REVERSAL' AND status='SUCCESS' AND details=?")) {
            statement.setString(1, "REVERSAL:" + originalTransactionId);
            try (ResultSet row = statement.executeQuery()) { return row.next(); }
        }
    }

    public List<TransactionRecord> ledger(Connection connection, long accountNumber, LocalDate through) throws SQLException {
        String sql = "SELECT * FROM bank_transaction WHERE status='SUCCESS' AND (source_account=? OR destination_account=?)" +
                (through == null ? "" : " AND created_at<?") + " ORDER BY created_at,transaction_id";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, accountNumber);
            statement.setLong(2, accountNumber);
            if (through != null) statement.setTimestamp(3, Timestamp.valueOf(through.plusDays(1).atStartOfDay()));
            try (ResultSet rows = statement.executeQuery()) {
                List<TransactionRecord> records = new ArrayList<>();
                while (rows.next()) records.add(read(rows));
                return List.copyOf(records);
            }
        }
    }

    public Map<TransactionStatus, Long> counts(Connection connection, LocalDate date) throws SQLException {
        Map<TransactionStatus, Long> counts = new EnumMap<>(TransactionStatus.class);
        for (TransactionStatus status : TransactionStatus.values()) counts.put(status, 0L);
        String sql = "SELECT status,COUNT(*) AS total FROM bank_transaction WHERE created_at>=? AND created_at<? GROUP BY status";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setTimestamp(1, Timestamp.valueOf(date.atStartOfDay()));
            statement.setTimestamp(2, Timestamp.valueOf(date.plusDays(1).atStartOfDay()));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) counts.put(TransactionStatus.valueOf(rows.getString("status")), rows.getLong("total"));
            }
        }
        return Map.copyOf(counts);
    }

    public Map<TransactionStatus, Long> allStatusCounts(Connection connection) throws SQLException {
        Map<TransactionStatus, Long> counts = new EnumMap<>(TransactionStatus.class);
        for (TransactionStatus status : TransactionStatus.values()) counts.put(status, 0L);
        try (PreparedStatement statement = connection.prepareStatement("SELECT status,COUNT(*) AS total FROM bank_transaction GROUP BY status");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) counts.put(TransactionStatus.valueOf(rows.getString("status")), rows.getLong("total"));
        }
        return Map.copyOf(counts);
    }

    public Map<TransactionType, Long> allTypeCounts(Connection connection) throws SQLException {
        Map<TransactionType, Long> counts = new EnumMap<>(TransactionType.class);
        for (TransactionType type : TransactionType.values()) counts.put(type, 0L);
        try (PreparedStatement statement = connection.prepareStatement("SELECT transaction_type,COUNT(*) AS total FROM bank_transaction GROUP BY transaction_type");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) counts.put(TransactionType.valueOf(rows.getString("transaction_type")), rows.getLong("total"));
        }
        return Map.copyOf(counts);
    }

    public Map<TransactionStatus, Long> countsBetween(Connection connection, LocalDate from, LocalDate through,
                                                      String ownerOrNull) throws SQLException {
        Map<TransactionStatus, Long> counts = new EnumMap<>(TransactionStatus.class);
        for (TransactionStatus status : TransactionStatus.values()) counts.put(status, 0L);
        StringBuilder sql = new StringBuilder("SELECT t.status,COUNT(*) AS total FROM bank_transaction t WHERE t.created_at>=? AND t.created_at<?");
        if (ownerOrNull != null) sql.append(" AND (t.actor_username=? OR (t.status='SUCCESS' AND EXISTS (SELECT 1 FROM bank_account a WHERE (a.account_no=t.source_account OR a.account_no=t.destination_account) AND a.owner_username=?)))");
        sql.append(" GROUP BY t.status");
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            statement.setTimestamp(1, Timestamp.valueOf(from.atStartOfDay()));
            statement.setTimestamp(2, Timestamp.valueOf(through.plusDays(1).atStartOfDay()));
            if (ownerOrNull != null) { statement.setString(3, ownerOrNull); statement.setString(4, ownerOrNull); }
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) counts.put(TransactionStatus.valueOf(rows.getString("status")), rows.getLong("total"));
            }
        }
        return Map.copyOf(counts);
    }

    public List<TransactionRecord> recent(Connection connection, int limit) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM bank_transaction ORDER BY created_at DESC,transaction_id DESC FETCH FIRST ? ROWS ONLY")) {
            statement.setInt(1, limit);
            try (ResultSet rows = statement.executeQuery()) {
                List<TransactionRecord> records = new ArrayList<>();
                while (rows.next()) records.add(read(rows));
                return List.copyOf(records);
            }
        }
    }

    public List<DailyTransactionMetric> dailyMetrics(Connection connection, LocalDate from, LocalDate through,
                                                     String ownerOrNull) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT CAST(t.created_at AS DATE) AS tx_date,t.transaction_type," +
                "SUM(CASE WHEN t.status='SUCCESS' THEN 1 ELSE 0 END) AS successes," +
                "SUM(CASE WHEN t.status='FAILED' THEN 1 ELSE 0 END) AS failures," +
                "SUM(CASE WHEN t.status='SUCCESS' THEN t.amount ELSE 0 END) AS successful_amount " +
                "FROM bank_transaction t WHERE t.created_at>=? AND t.created_at<?");
        if (ownerOrNull != null) sql.append(" AND (t.actor_username=? OR (t.status='SUCCESS' AND EXISTS (SELECT 1 FROM bank_account a WHERE (a.account_no=t.source_account OR a.account_no=t.destination_account) AND a.owner_username=?)))");
        sql.append(" GROUP BY CAST(t.created_at AS DATE),t.transaction_type ORDER BY tx_date,t.transaction_type");
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            statement.setTimestamp(1, Timestamp.valueOf(from.atStartOfDay()));
            statement.setTimestamp(2, Timestamp.valueOf(through.plusDays(1).atStartOfDay()));
            if (ownerOrNull != null) { statement.setString(3, ownerOrNull); statement.setString(4, ownerOrNull); }
            try (ResultSet rows = statement.executeQuery()) {
                List<DailyTransactionMetric> metrics = new ArrayList<>();
                while (rows.next()) metrics.add(new DailyTransactionMetric(
                        rows.getDate("tx_date").toLocalDate(), TransactionType.valueOf(rows.getString("transaction_type")),
                        rows.getLong("successes"), rows.getLong("failures"), rows.getBigDecimal("successful_amount")));
                return List.copyOf(metrics);
            }
        }
    }

    public long countActorSince(Connection connection, String actor, Instant since) throws SQLException {
        return count(connection, "SELECT COUNT(*) FROM bank_transaction WHERE actor_username=? AND created_at>=?", actor, since);
    }

    public long countActorFailuresSince(Connection connection, String actor, Instant since) throws SQLException {
        return count(connection, "SELECT COUNT(*) FROM bank_transaction WHERE actor_username=? AND status='FAILED' AND created_at>=?", actor, since);
    }

    public long countWithdrawalsSince(Connection connection, String actor, Long accountNumber, Instant since) throws SQLException {
        if (accountNumber == null) return 0;
        try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM bank_transaction WHERE actor_username=? AND transaction_type='WITHDRAW' AND source_account=? AND created_at>=?")) {
            statement.setString(1, actor); statement.setLong(2, accountNumber); statement.setTimestamp(3, Timestamp.from(since));
            try (ResultSet row = statement.executeQuery()) { row.next(); return row.getLong(1); }
        }
    }

    private long count(Connection connection, String sql, String actor, Instant since) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, actor); statement.setTimestamp(2, Timestamp.from(since));
            try (ResultSet row = statement.executeQuery()) { row.next(); return row.getLong(1); }
        }
    }

    private TransactionRecord read(ResultSet row) throws SQLException {
        long sourceValue = row.getLong("source_account");
        Long source = row.wasNull() ? null : sourceValue;
        long destinationValue = row.getLong("destination_account");
        Long destination = row.wasNull() ? null : destinationValue;
        return new TransactionRecord(row.getString("transaction_id"), TransactionType.valueOf(row.getString("transaction_type")),
                source, destination, row.getBigDecimal("amount"), TransactionStatus.valueOf(row.getString("status")),
                row.getString("failure_reason"), row.getString("details"), row.getString("actor_username"),
                row.getTimestamp("created_at").toInstant());
    }

    public record IdempotentRecord(TransactionRecord transaction, String requestFingerprint) { }

    public TransactionPage searchPage(Connection connection, TransactionSearchCriteria criteria, String ownerOrNull) throws SQLException {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (criteria.transactionId() != null && !criteria.transactionId().isBlank()) {
            where.append(" AND LOWER(t.transaction_id) LIKE ?");
            params.add("%" + criteria.transactionId().trim().toLowerCase(Locale.ROOT) + "%");
        }
        if (criteria.accountNumber() != null) {
            where.append(" AND (t.source_account=? OR t.destination_account=?)");
            params.add(criteria.accountNumber());
            params.add(criteria.accountNumber());
        }
        if (criteria.query() != null && !criteria.query().isBlank()) {
            String p = "%" + criteria.query().trim().toLowerCase(Locale.ROOT) + "%";
            where.append(" AND (LOWER(COALESCE(t.details,'')) LIKE ? OR LOWER(t.actor_username) LIKE ? OR " +
                    "EXISTS (SELECT 1 FROM beneficiary b WHERE b.owner_username=t.actor_username AND " +
                    "(b.account_no=t.destination_account OR b.account_no=t.source_account) AND " +
                    "(LOWER(b.nickname) LIKE ? OR LOWER(b.recipient_name) LIKE ?)))");
            params.add(p); params.add(p); params.add(p); params.add(p);
        }
        if (criteria.exactAmount() != null) {
            where.append(" AND t.amount=?");
            params.add(criteria.exactAmount());
        }
        if (criteria.minAmount() != null) {
            where.append(" AND t.amount>=?");
            params.add(criteria.minAmount());
        }
        if (criteria.maxAmount() != null) {
            where.append(" AND t.amount<=?");
            params.add(criteria.maxAmount());
        }
        if (criteria.fromDate() != null) {
            where.append(" AND t.created_at>=?");
            params.add(Timestamp.valueOf(criteria.fromDate().atStartOfDay()));
        }
        if (criteria.throughDate() != null) {
            where.append(" AND t.created_at<?");
            params.add(Timestamp.valueOf(criteria.throughDate().plusDays(1).atStartOfDay()));
        }
        if (criteria.type() != null) {
            where.append(" AND t.transaction_type=?");
            params.add(criteria.type().name());
        }
        if (criteria.status() != null) {
            where.append(" AND t.status=?");
            params.add(criteria.status().name());
        }
        if (ownerOrNull != null) {
            where.append(" AND (t.actor_username=? OR (t.status='SUCCESS' AND EXISTS (SELECT 1 FROM bank_account a WHERE (a.account_no=t.source_account OR a.account_no=t.destination_account) AND a.owner_username=?)))");
            params.add(ownerOrNull);
            params.add(ownerOrNull);
        }
        long total;
        try (PreparedStatement count = connection.prepareStatement("SELECT COUNT(*) FROM bank_transaction t" + where)) {
            bind(count, params);
            try (ResultSet row = count.executeQuery()) { row.next(); total = row.getLong(1); }
        }
        String orderBy = switch (criteria.sortOrder() == null ? TransactionSearchCriteria.SortOrder.NEWEST : criteria.sortOrder()) {
            case OLDEST -> " ORDER BY t.created_at ASC, t.transaction_id ASC";
            case HIGHEST_AMOUNT -> " ORDER BY t.amount DESC, t.created_at DESC";
            case LOWEST_AMOUNT -> " ORDER BY t.amount ASC, t.created_at DESC";
            case NEWEST -> " ORDER BY t.created_at DESC, t.transaction_id DESC";
        };
        int page = Math.max(0, criteria.page());
        int pageSize = Math.max(1, Math.min(100, criteria.pageSize()));
        long offset = Math.multiplyExact((long) page, pageSize);
        String sql = "SELECT t.* FROM bank_transaction t" + where + orderBy + " OFFSET ? ROWS FETCH NEXT ? ROWS ONLY";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, params);
            statement.setLong(params.size() + 1, offset);
            statement.setInt(params.size() + 2, pageSize);
            try (ResultSet rows = statement.executeQuery()) {
                List<TransactionRecord> records = new ArrayList<>();
                while (rows.next()) records.add(read(rows));
                long pages = total == 0 ? 0 : (total + pageSize - 1) / pageSize;
                return new TransactionPage(records, page, pageSize, total, pages);
            }
        }
    }

    public Map<TransactionType, BigDecimal> totalsByType(Connection connection, String ownerOrNull) throws SQLException {
        Map<TransactionType, BigDecimal> totals = new EnumMap<>(TransactionType.class);
        for (TransactionType type : TransactionType.values()) totals.put(type, BigDecimal.ZERO.setScale(2));
        StringBuilder sql = new StringBuilder("SELECT t.transaction_type, COALESCE(SUM(t.amount),0) AS total FROM bank_transaction t WHERE t.status='SUCCESS'");
        if (ownerOrNull != null) {
            sql.append(" AND (t.actor_username=? OR EXISTS (SELECT 1 FROM bank_account a WHERE (a.account_no=t.source_account OR a.account_no=t.destination_account) AND a.owner_username=?))");
        }
        sql.append(" GROUP BY t.transaction_type");
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            if (ownerOrNull != null) { statement.setString(1, ownerOrNull); statement.setString(2, ownerOrNull); }
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    totals.put(TransactionType.valueOf(rows.getString("transaction_type")), rows.getBigDecimal("total"));
                }
            }
        }
        return Map.copyOf(totals);
    }
}
