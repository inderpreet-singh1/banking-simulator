package com.example.bank.service;

import com.example.bank.model.AccountStatementBalance;
import com.example.bank.model.TransactionRecord;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public record StatementSnapshot(List<TransactionRecord> transactions,
                                List<AccountStatementBalance> accountBalances,
                                Map<String, BigDecimal> runningBalances) {
    public StatementSnapshot {
        transactions = List.copyOf(transactions);
        accountBalances = List.copyOf(accountBalances);
        runningBalances = Map.copyOf(runningBalances);
    }
}
