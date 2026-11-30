package com.example.bank.model;

import java.time.Instant;

public record FraudAlert(String id, String transactionId, String actorUsername, Long accountNumber,
                         String ruleCode, String severity, String description, Instant createdAt,
                         boolean acknowledged, FraudAlertStatus reviewStatus,
                         String reviewedBy, Instant reviewedAt, int riskScore) {
    public FraudAlert(String id, String transactionId, String actorUsername, Long accountNumber,
                      String ruleCode, String severity, String description, Instant createdAt,
                      boolean acknowledged, FraudAlertStatus reviewStatus, String reviewedBy, Instant reviewedAt) {
        this(id, transactionId, actorUsername, accountNumber, ruleCode, severity, description, createdAt,
                acknowledged, reviewStatus, reviewedBy, reviewedAt, 0);
    }

    public FraudAlert(String id, String transactionId, String actorUsername, Long accountNumber,
                      String ruleCode, String severity, String description, Instant createdAt,
                      boolean acknowledged) {
        this(id, transactionId, actorUsername, accountNumber, ruleCode, severity, description, createdAt,
                acknowledged, acknowledged ? FraudAlertStatus.REVIEWED : FraudAlertStatus.NEW, null, null, 0);
    }
}
