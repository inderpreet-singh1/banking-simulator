package com.example.bank.model;

import java.time.Instant;

public record UserProfile(
        String username,
        String displayName,
        String email,
        String mobile,
        String address,
        boolean notifyTransactions,
        boolean notifySecurity,
        boolean notifyUpcoming,
        Instant updatedAt
) { }
