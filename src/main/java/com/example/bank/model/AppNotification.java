package com.example.bank.model;

import java.time.Instant;

public record AppNotification(
        String id,
        String username,
        String category,
        String title,
        String message,
        boolean read,
        Instant createdAt
) { }
