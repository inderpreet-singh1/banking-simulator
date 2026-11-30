package com.example.bank.model;

import java.util.List;

public record TransactionPage(List<TransactionRecord> transactions, int page, int pageSize,
                             long totalRecords, long totalPages) {
    public TransactionPage {
        transactions = List.copyOf(transactions);
    }
}
