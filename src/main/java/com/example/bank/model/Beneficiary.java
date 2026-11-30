package com.example.bank.model;

import java.time.Instant;
import java.math.BigDecimal;

public record Beneficiary(
        long id,
        String ownerUsername,
        long accountNumber,
        String recipientName,
        String nickname,
        boolean favorite,
        boolean active,
        BigDecimal dailyLimit,
        Instant lastUsedAt,
        Instant createdAt
) { }
