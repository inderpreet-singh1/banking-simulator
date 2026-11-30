package com.example.bank.model;

import java.time.Instant;

/** Persisted administrative configuration for one fraud scoring rule. */
public record FraudRuleConfig(String ruleCode, boolean enabled, int weight,
                              String updatedBy, Instant updatedAt) { }
