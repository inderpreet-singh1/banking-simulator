package com.example.bank.model;

import java.time.Instant;

/** Results from restoring a SQL backup into an isolated database and checking it. */
public record BackupVerificationReport(long users, long accounts, long transactions,
                                       boolean ledgerBalanced, String sha256, Instant verifiedAt) {
    public boolean isValid() { return ledgerBalanced; }
}
