package com.example.bank.dao;

import com.example.bank.model.ReconciliationReport;
import com.example.bank.model.TransactionRecord;
import com.example.bank.model.TransactionType;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class LedgerDao {
    private static final String CUSTOMER = "CUSTOMER_ACCOUNT";
    private static final String CASH = "EXTERNAL_CASH";

    public void post(Connection connection, TransactionRecord transaction) throws SQLException {
        if (transaction.status().name().equals("FAILED")) return;
        Long source = transaction.sourceAccount();
        Long destination = transaction.destinationAccount();
        BigDecimal amount = transaction.amount();
        String id = transaction.id();
        String description = transaction.type().name();
        switch (transaction.type()) {
            case OPEN_ACCOUNT, DEPOSIT -> {
                if (amount.signum() == 0) return;
                entry(connection, id + ":debit:" + CASH, id, null, CASH, "DEBIT", amount, description, transaction.createdAt());
                entry(connection, id + ":credit:" + destination, id, destination, CUSTOMER, "CREDIT", amount, description, transaction.createdAt());
            }
            case WITHDRAW -> {
                entry(connection, id + ":debit:" + source, id, source, CUSTOMER, "DEBIT", amount, description, transaction.createdAt());
                entry(connection, id + ":credit:" + CASH, id, null, CASH, "CREDIT", amount, description, transaction.createdAt());
            }
            case TRANSFER -> {
                entry(connection, id + ":debit:" + source, id, source, CUSTOMER, "DEBIT", amount, description, transaction.createdAt());
                entry(connection, id + ":credit:" + destination, id, destination, CUSTOMER, "CREDIT", amount, description, transaction.createdAt());
            }
            case REVERSAL -> {
                if (source != null) entry(connection, id + ":debit:" + source, id, source, CUSTOMER, "DEBIT", amount, description, transaction.createdAt());
                else entry(connection, id + ":debit:" + CASH, id, null, CASH, "DEBIT", amount, description, transaction.createdAt());
                if (destination != null) entry(connection, id + ":credit:" + destination, id, destination, CUSTOMER, "CREDIT", amount, description, transaction.createdAt());
                else entry(connection, id + ":credit:" + CASH, id, null, CASH, "CREDIT", amount, description, transaction.createdAt());
            }
            case STATUS_CHANGE -> { }
        }
    }

    public void backfillAndReconcileOpeningBalances(Connection connection) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT transaction_id,transaction_type,source_account,destination_account,amount,status,actor_username,created_at " +
                        "FROM bank_transaction WHERE status='SUCCESS' ORDER BY created_at,transaction_id");
             ResultSet rows = query.executeQuery()) {
            while (rows.next()) {
                String id = rows.getString("transaction_id");
                TransactionType type = TransactionType.valueOf(rows.getString("transaction_type"));
                long sourceValue = rows.getLong("source_account");
                Long source = rows.wasNull() ? null : sourceValue;
                long destinationValue = rows.getLong("destination_account");
                Long destination = rows.wasNull() ? null : destinationValue;
                TransactionRecord transaction = new TransactionRecord(id, type, source, destination,
                        rows.getBigDecimal("amount"), com.example.bank.model.TransactionStatus.SUCCESS,
                        null, null, rows.getString("actor_username"), rows.getTimestamp("created_at").toInstant());
                post(connection, transaction);
            }
        }

        try (PreparedStatement query = connection.prepareStatement(
                "SELECT a.account_no,a.balance,COALESCE(SUM(CASE WHEN e.entry_side='CREDIT' THEN e.amount ELSE -e.amount END),0) AS ledger_balance " +
                        "FROM bank_account a LEFT JOIN ledger_entry e ON e.account_no=a.account_no GROUP BY a.account_no,a.balance ORDER BY a.account_no");
             ResultSet rows = query.executeQuery()) {
            while (rows.next()) {
                long account = rows.getLong("account_no");
                BigDecimal variance = rows.getBigDecimal("balance").subtract(rows.getBigDecimal("ledger_balance"));
                if (variance.signum() == 0) continue;
                BigDecimal amount = variance.abs();
                boolean positive = variance.signum() > 0;
                String key = "MIGRATION:1:" + account;
                String accountSide = positive ? "CREDIT" : "DEBIT";
                String cashSide = positive ? "DEBIT" : "CREDIT";
                entry(connection, key + ":cash", null, null, CASH, cashSide, amount, "Legacy opening balance reconciliation", Instant.now());
                entry(connection, key + ":account", null, account, CUSTOMER, accountSide, amount, "Legacy opening balance reconciliation", Instant.now());
            }
        }
    }

    public ReconciliationReport reconcile(Connection connection) throws SQLException {
        BigDecimal debits;
        BigDecimal credits;
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT COALESCE(SUM(CASE WHEN entry_side='DEBIT' THEN amount ELSE 0 END),0) AS debits," +
                        "COALESCE(SUM(CASE WHEN entry_side='CREDIT' THEN amount ELSE 0 END),0) AS credits FROM ledger_entry");
             ResultSet row = query.executeQuery()) {
            row.next();
            debits = row.getBigDecimal("debits");
            credits = row.getBigDecimal("credits");
        }
        List<ReconciliationReport.BalanceVariance> variances = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT a.account_no,a.balance,COALESCE(SUM(CASE WHEN e.entry_side='CREDIT' THEN e.amount ELSE -e.amount END),0) AS ledger_balance " +
                        "FROM bank_account a LEFT JOIN ledger_entry e ON e.account_no=a.account_no GROUP BY a.account_no,a.balance ORDER BY a.account_no");
             ResultSet rows = query.executeQuery()) {
            while (rows.next()) {
                BigDecimal balance = rows.getBigDecimal("balance");
                BigDecimal ledgerBalance = rows.getBigDecimal("ledger_balance");
                BigDecimal variance = balance.subtract(ledgerBalance);
                if (variance.signum() != 0) variances.add(new ReconciliationReport.BalanceVariance(
                        rows.getLong("account_no"), balance, ledgerBalance, variance));
            }
        }
        return new ReconciliationReport(Instant.now(), debits, credits, variances);
    }

    private void entry(Connection connection, String key, String transactionId, Long accountNumber,
                       String accountCode, String side, BigDecimal amount, String description,
                       Instant timestamp) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO ledger_entry(posting_key,transaction_id,account_no,account_code,entry_side,amount,description,posted_at) VALUES(?,?,?,?,?,?,?,?)")) {
            insert.setString(1, key);
            insert.setString(2, transactionId);
            if (accountNumber == null) insert.setNull(3, java.sql.Types.BIGINT); else insert.setLong(3, accountNumber);
            insert.setString(4, accountCode);
            insert.setString(5, side);
            insert.setBigDecimal(6, amount);
            insert.setString(7, description);
            insert.setTimestamp(8, Timestamp.from(timestamp));
            insert.executeUpdate();
        }
    }
}
