package com.example.bank.model;

import java.math.BigDecimal;
import java.time.LocalDate;

public record TransactionSearchCriteria(
        String transactionId,
        Long accountNumber,
        String query,
        BigDecimal exactAmount,
        BigDecimal minAmount,
        BigDecimal maxAmount,
        LocalDate fromDate,
        LocalDate throughDate,
        TransactionType type,
        TransactionStatus status,
        SortOrder sortOrder,
        int page,
        int pageSize
) {
    public enum SortOrder { NEWEST, OLDEST, HIGHEST_AMOUNT, LOWEST_AMOUNT }
}
