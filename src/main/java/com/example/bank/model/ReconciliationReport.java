package com.example.bank.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record ReconciliationReport(Instant checkedAt, BigDecimal totalDebits, BigDecimal totalCredits,
                                   List<BalanceVariance> variances) {
    public ReconciliationReport {
        variances = List.copyOf(variances);
    }

    public boolean isBalanced() {
        return totalDebits.compareTo(totalCredits) == 0 && variances.isEmpty();
    }

    public record BalanceVariance(long accountNumber, BigDecimal accountBalance, BigDecimal ledgerBalance,
                                  BigDecimal variance) { }
}
