package com.example.bank.service;

import com.example.bank.model.TransactionRecord;
import com.example.bank.model.FraudAlert;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** Small dependency-free CSV export for authorized statement rows. */
public final class CsvDocumentService {
    private static final String HEADER = "transaction_id,type,status,source_account,destination_account,amount,failure_reason,details,actor_username,created_at\r\n";

    public byte[] transactions(List<TransactionRecord> rows) {
        StringBuilder csv = new StringBuilder("\uFEFF").append(HEADER);
        for (TransactionRecord row : rows) {
            csv.append(field(row.id())).append(',').append(field(row.type().name())).append(',')
                    .append(field(row.status().name())).append(',').append(field(row.sourceAccount()))
                    .append(',').append(field(row.destinationAccount())).append(',').append(field(row.amount().toPlainString()))
                    .append(',').append(field(row.failureReason())).append(',').append(field(row.details()))
                    .append(',').append(field(row.actorUsername())).append(',').append(field(row.createdAt().toString()))
                    .append("\r\n");
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    public byte[] fraudAlerts(List<FraudAlert> alerts) {
        StringBuilder csv = new StringBuilder("\uFEFFalert_id,transaction_id,actor_username,account_number,rule,severity,risk_score,review_status,reviewed_by,created_at,reviewed_at,description\r\n");
        for (FraudAlert alert : alerts) {
            csv.append(field(alert.id())).append(',').append(field(alert.transactionId())).append(',')
                    .append(field(alert.actorUsername())).append(',').append(field(alert.accountNumber())).append(',')
                    .append(field(alert.ruleCode())).append(',').append(field(alert.severity())).append(',')
                    .append(alert.riskScore()).append(',').append(field(alert.reviewStatus())).append(',')
                    .append(field(alert.reviewedBy())).append(',').append(field(alert.createdAt())).append(',')
                    .append(field(alert.reviewedAt())).append(',').append(field(alert.description())).append("\r\n");
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    private String field(Object value) {
        if (value == null) return "";
        String text = value.toString();
        int firstMeaningful = 0;
        while (firstMeaningful < text.length() && Character.isWhitespace(text.charAt(firstMeaningful))) firstMeaningful++;
        if (firstMeaningful < text.length() && "=+-@\t\r".indexOf(text.charAt(firstMeaningful)) >= 0) text = "'" + text;
        return text.matches("(?s).*[\\r\\n,\"].*") ? '"' + text.replace("\"", "\"\"") + '"' : text;
    }
}
