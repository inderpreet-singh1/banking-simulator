# Banking Simulator 2.0.0 → 2.0.1 Audit & Discrepancy Report

> Historical release record retained for version history. It is not the 2.0.5 feature audit; see `FEATURE_VERIFICATION_MATRIX_2.0.5.md`, `TEST_RESULTS_2.0.5.md`, and `RELEASE_NOTES.md` for current status.

**Audit Date**: 2026-11-20  
**Baseline**: `banking-simulator-2.0.0-source.zip` (tagged `v2.0.0-baseline` in Git)

## Identified Discrepancies & Defects

| # | Severity | Area | Finding in 2.0.0 Baseline | Resolution in 2.0.1 |
|---|---|---|---|---|
| 1 | High | Version Consistency | `pom.xml` declared `<version>1.0.0</version>` and `README.md` referenced `banking-simulator-1.0.0-all.jar` despite the 2.0.0 archive name. | Updated `pom.xml` to `2.0.1` and synchronized all documentation and JAR references. |
| 2 | High | JavaFX Security | `BankingDesktopApp.operationForm("Transfer", true)` called `banking.transfer(...)` without verifying the user's Transaction PIN when configured. | Updated JavaFX transfer flow to prompt for Transaction PIN and call `banking.transferWithPin(...)` when a PIN is configured. |
| 3 | Medium | JavaFX UI | `BankingDesktopApp.eyeToggle` toggled `hideBalances` and refreshed `accountsTable`, but the `Balance` column cell factory ignored `hideBalances` and still showed raw balances. | Updated `accountsTable()` balance column to render `"******"` when `hideBalances` is true. |
| 4 | High | Database Migration | Existing 1.0.0 H2 databases had `bank_account` created with `CHECK (status IN ('ACTIVE','INACTIVE','FROZEN'))`, which would reject `CLOSED` on account closure. | Added Migration 7 in `Database.java` to drop legacy status check constraints on `bank_account` and allow `'CLOSED'`. |
| 5 | Medium | Browser UI & E2E Compatibility | `CustomerPages.dashboard` omitted `id="accounts"` and used `/account?account=` instead of `/account?number=`, breaking `BrowserE2EIT` selectors; `accountDetailsPage`, `statementPage`, `reportPage`, `reconciliationPage`, and `transactionPage` used the legacy `page(...)` wrapper without the new sidebar/bottom-nav. | Restored `id="accounts"` and `/account?number=` compatibility, accepted both `number` and `account` params, and unified all authenticated pages under `WebUi.page(...)`. |
| 6 | Medium | Transaction Search UX | `CustomerPages.transactionSearchPage` threw unhandled `NumberFormatException`/`DateTimeParseException` on invalid search inputs and dropped active filter query parameters in Previous/Next pagination links. | Added safe input parsing with inline validation feedback and preserved all query parameters across pagination links. |
| 7 | Low | PIN Concurrency | `PinService.setPin` checked `exists(...)` before `INSERT`, which could throw raw `BankException` under a simultaneous race. | Added SQLState `23*` handling in `PinService.setPin` to return a clean `ValidationException`. |
| 8 | High | Test Coverage & E2E | `BrowserE2EIT` and `BankingDesktopUiIT` only tested 1 narrow flow each; `BankingExpansionTest` needed broader negative/concurrency/migration/admin coverage. | Expanded `BankingExpansionTest`, `BrowserE2EIT`, and `BankingDesktopUiIT` to cover all major workflows, PIN security, search, and admin RBAC. |
| 9 | Info | Build Environment | Sandbox VM has OpenJDK 17.0.21 JRE without `javac` or offline Maven Central cache; `docs/coverage-summary.md` and `docs/test-results.txt` reflect the 2026-11-07 baseline run. | Documented exact local reproduction commands (`./mvnw clean test`, `./mvnw verify`, `./mvnw package`) and clearly separated static verification from Maven execution. |
