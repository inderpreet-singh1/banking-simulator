package com.example.bank.model;

import java.math.BigDecimal;
import java.util.Map;

/** Current alert volume and risk distribution for administrator monitoring. */
public record FraudAnalyticsSnapshot(long totalAlerts, long openAlerts, long highRiskAlerts,
                                     BigDecimal averageRiskScore, Map<String, Long> alertsByRule,
                                     Map<FraudAlertStatus, Long> alertsByStatus) { }
