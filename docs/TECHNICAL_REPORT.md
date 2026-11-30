# Technical Report: Concurrent Banking Simulator

## Objective

This project models a small banking service that accepts concurrent customer operations while keeping account balances and transaction history consistent. It provides a console UI, a local browser UI, and a JavaFX desktop UI over the same service layer. It demonstrates object-oriented account types, validation and exceptions, database-backed atomic updates, password hashing, role checks, and thread-pool execution.

## Design

`BankAccount` is an abstract model with `SavingsAccount` and `CurrentAccount` implementations. The withdrawal rule is polymorphic: savings accounts retain a minimum of `500.00`, while current accounts may reach zero. `BankingService` applies rules through `AccountRepository` and JDBC DAOs. `AuthService` handles registration/login, PBKDF2 hashes, username normalization, dummy-hash checks, persisted failed-login tracking, and one-minute lockouts. H2 supplies durable file storage and generated account numbers.

`BankingContext` wires the shared services once. The console app remains the default entry point, `--web` starts the localhost-only HTML/CSS/JavaScript interface, and Maven's `javafx:run` goal starts the JavaFX desktop interface. Neither UI duplicates banking rules: both call the same service methods as the console. The web UI uses expiring in-memory sessions, session rotation after login, CSRF form tokens, output escaping, and browser security headers. JavaFX database operations run on a bounded background executor to keep the interface responsive.

Both graphical interfaces also use the shared monitoring, analytics, idempotency, and PDF services. Web money forms and JavaFX actions submit a UUID idempotency key; the database stores a request fingerprint with a unique key so concurrent retries cannot apply the same movement twice. Admin monitoring combines live in-process operations and worker names with persistent transaction counts, recent records, fraud alerts, measured execution/database response times, peak concurrency, rolling throughput, local lock contention/wait, and account row-lock acquisition time. Both dashboards plot recent execution/database latency and transactions per second. Performance counters intentionally reset on application start; transaction history and account data remain persistent. Analytics are queried from recorded transactions and current account data, scoped to the signed-in customer unless the actor is an administrator. PDF statements and receipts are generated only after the normal statement/transaction authorization checks pass.

The browser and JavaFX interfaces also expose account detail and profile/security views using authorized account summaries and the existing password-change flow. Customers can edit a persisted display name in either graphical interface; the change is validated and recorded in the security audit trail without changing the normalized sign-in username. Migration 5 backfills existing users with their username as the initial display name. Browser account detail links are backed by the service ownership check and include recent activity. Loading placeholders, reduced-motion behavior, keyboard focus styles, responsive layouts, accessible live status text, confirmation dialogs, and transient success notices improve the interaction without moving transaction rules into the UI.

Statements reconstruct per-account settled balances from successful double-entry ledger postings, including the opposite effect of reversal entries. History queries use bounded database pagination with the same ownership, date, account, and status filters. PDFs show opening and closing balances, and single-account PDFs show the running balance after each listed transaction. Status and date filters select displayed rows; they do not remove successful entries from the balance reconstruction.

## Transaction consistency

Each operation checks out a JDBC connection from H2's bounded connection pool and starts a database transaction. A transfer locks both account rows in ascending account-number order, verifies source ownership and both account statuses, updates both balances, inserts a success history row and its balanced debit/credit ledger entries, then commits. Recipients may be other customers. Administrators can reverse one successful deposit, withdrawal, or transfer; the original transaction and affected account rows are locked, duplicate reversals are rejected, and reverse balance changes, history, and inverse ledger postings commit atomically. Ordered `ReentrantLock` stripes coordinate operations inside one process; database row locks coordinate service instances. Any business or SQL error rolls back the changes. Failure history is recorded after rollback. H2 lock-timeout errors are retried once.

Deposits, withdrawals, and transfers are checked against configurable per-movement and gross per-user daily limits. The app locks the user's database row before calculating today's successful movement total, so concurrent transactions and multiple service instances share the same allowance. Limits default to 50000.00 and 100000.00 and can be changed with BANK_MAX_TRANSACTION_AMOUNT and BANK_DAILY_TRANSACTION_LIMIT.

The `schema_version` table tracks ledger backfill, persistent authentication/audit changes, fraud-scoring configuration, password reset support, and editable user profiles. Existing successful transaction history is posted into the ledger; any remaining account balance difference is represented by an explicit legacy opening adjustment. Admin reconciliation compares each account balance with the ledger net balance and checks total debits against total credits.

Account statements filter by account, date range, and status; transaction IDs support direct lookup. Browser and JavaFX interfaces export those same authorized filters as UTF-8 CSV or formatted XLSX workbooks. Excel amount cells are stored as text so the full decimal representation remains exact. Admin reports count statuses and list failed attempts for a selected day or month; browser reports can export the period in either format. Status changes retain the old and new values in the audit record. The `--seed` script inserts example opening transactions without resetting balances. Account and transaction records persist after process restart in the H2 database file.

Fraud detection evaluates rules for large money movements, rapid activity, repeated failed operations, and repeated withdrawals. Rule enablement and risk weights persist in `fraud_rule_config`; administrator edits are written to `fraud_rule_audit`. Each alert stores the capped sum of weights for the enabled rules triggered by that transaction, and the dashboards summarize alert volume, open reviews, high-risk alerts, average score, and counts by rule. Administrators can search alerts by rule, review status, actor, account, transaction ID, and date range. Thresholds remain configurable through the documented environment settings. Alerts annotate activity; they do not block or roll back otherwise valid transactions.

Administrators can export fraud alerts as CSV or XLSX from web reports or the JavaFX monitor. The browser report includes up to 500 latest matching rows for the selected period; JavaFX exports the currently filtered monitor results (up to 200 rows). CSV formula-leading text is neutralized; XLSX stores untrusted values only as inline text cells, so exported content is not interpreted as formulas.

Administrators can review alerts as `REVIEWED`, `DISMISSED`, or `ESCALATED`, optionally adding a note. The current review status, reviewer, and timestamp live on the alert; every review change is also appended to `fraud_alert_review` in the same JDBC transaction.

## Concurrency demonstration

Run `java -jar target/banking-simulator-1.0.0-all.jar --demo`. It uses an isolated in-memory database, authenticates a demo admin, and runs eight worker threads for 100 deposits, 50 transfers, and 20 withdrawals. The demo asserts balances `10750.00` and `10210.00`, then checks that exactly 10 of 30 concurrent `10.00` withdrawals against `100.00` succeed while 20 fail. The transcript is in `concurrent-demo-output.txt`.

## Security and validation

Passwords are stored as randomly salted PBKDF2-HMAC-SHA256 hashes. Unknown users run through a dummy hash; usernames are case-insensitive, and five failures in a one-minute window lock a username for one minute. The failure counter survives application restarts. Persistent security events cover registration, login outcomes, password changes, password-reset issue/completion, and web-session revocation. Reset codes are admin-issued, single-use, stored only as SHA-256 hashes, and expire after 15 minutes; browser and JavaFX users can redeem them, which clears lockout state and active browser sessions. Administrators deliver codes outside the simulator through a verified private channel. Unknown attempted usernames are represented as `<unknown user>` and associated with a SHA-256 identifier; passwords and reset codes are never written to audit records. Authenticated principals can only be constructed inside the service package. Ownership is checked in services, not only in the console. Monetary values use `BigDecimal`; oversized resulting balances are rejected before SQL.

## Verification

The combined `.\mvnw.cmd '-Pbrowser-e2e,desktop-e2e' verify` run passed under the supported JDK 17.0.21 runtime: 52 regular tests (including the live HTTP server smoke test), one Chrome browser test, and one JavaFX interaction test completed with zero failures, errors, or skips. The JavaFX test also exported and opened a statement workbook through the actual desktop button. This Windows runner needed `-Djdk.net.unixdomain.tmpdir=C:\banktmp` in `JAVA_TOOL_OPTIONS` so the JVM could initialize its selector wakeup socket; the workaround is documented in `ui-e2e-results.md`. The JaCoCo report in `coverage-report/` records 68.64% instruction coverage and 55.56% branch coverage across the combined run. Raw Maven output is in `test-results.txt`; detailed UI outcomes are in `ui-e2e-results.md`.

`--backup <file.sql>` stages the configured H2 database dump, restores it in an isolated temporary database, reconciles balances and ledger totals, then moves the verified file into place with an atomic rename when supported. `--restore <file.sql>` performs the same verification before importing into a database with no users, accounts, or transactions. A restore/backup integration test confirms counts, SHA-256 reporting, corruption rejection, balances, and transaction IDs survive the cycle. Browser routes are covered in-process and by an opt-in Selenium scenario; the opt-in JavaFX test exercises the actual desktop registration, login, profile, deposit-confirmation, and statement-export flows. A manual cross-layout checklist is in `ui-smoke-checklist.md`.

## Limitations

This is a local, single-node teaching simulator. Deposits model outside cash and do not debit an external source. Five failed attempts can temporarily lock any username, including `admin`, so a person who knows the name can deliberately cause a one-minute denial of login. A production system should use layered abuse-resistant throttling. H2 and the seeded demo credentials make evaluation easy; set `BANK_REQUIRE_ADMIN_PASSWORD=true` and `BANK_ADMIN_PASSWORD` to require an explicit admin secret at startup. A public financial service needs a production database deployment, credential rotation and secrets management, stronger operational controls, audit retention policies, and an independent security review. The implementation does not model interest, fees, cheque processing, external payment rails, or multi-currency conversion.

The browser server binds to loopback. For local demonstration, HTTP is used when no TLS keystore is configured; deployment can enable embedded HTTPS using `BANK_WEB_KEYSTORE`, `BANK_WEB_KEYSTORE_PASSWORD`, and `BANK_WEB_KEYSTORE_TYPE`. The session cookie is `Secure` whenever HTTPS is configured. The server expires idle sessions, limits each account to five active sessions, and caps the session map at 5,000 entries. Web sessions are in memory and are invalidated when the process stops.

## Future scope

- Add optional TOTP multi-factor authentication with recovery codes, rate limits, and audited enrollment/revocation.
- Deliver password-reset codes through a configured email or SMS provider instead of administrator handoff.
- Add cross-browser CI coverage for the real-browser scenario.
- Add verified contact channels and privacy controls to the current display-name-only profile.
- Add encrypted backup files with retention/rotation, and an off-machine backup target.
- Move from embedded H2 and process-local sessions/metrics to a managed database, shared session revocation, distributed telemetry, and high-availability deployment before serving real customers.

## Viva prompts

1. Why use `BigDecimal`? It represents decimal amounts without binary floating-point rounding.
2. How is double spending prevented? Each operation locks the rows it reads before checking and updating the balance.
3. Why order transfer locks? Every transfer acquires rows in the same order, so opposite-direction transfers do not form a lock cycle.
4. How is a transfer atomic? Both balance updates and the success history insert share one JDBC commit boundary.
5. How are failures audited? The operation transaction rolls back first, then a failed transaction row is committed separately.
6. How do account types differ? Their minimum-balance rules are implemented through subclasses and polymorphic withdrawal checks.
