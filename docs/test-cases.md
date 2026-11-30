# Test Cases and Results — 2.0.6

The current run summary is [`TEST_RESULTS_2.0.6.md`](TEST_RESULTS_2.0.6.md) and the compact result log is [`test-results.txt`](test-results.txt). In 2.0.6, 70 unit tests passed; separate opt-in browser and JavaFX profiles each passed their one interface test. See `ui-e2e-results.md` for the tested paths and limits.

## BankingServiceTest

| Test | Scenario and expected result |
| --- | --- |
| `failedWithdrawalIsRecordedAndDoesNotChangeBalance` | A savings withdrawal below the minimum is rejected and retained as a failed history row. |
| `adminCanReverseDepositAndTransferOnceWithBalancedLedger` | Admin reversal restores balances, writes linked history and balanced ledger entries, and cannot be repeated. |
| `simultaneousServiceInstancesCannotReverseTheSameTransactionTwice` | Two service instances race to reverse one movement; only one commits. |
| `transferIsAllOrNothingWhenFundsAreInsufficient` | An insufficient transfer leaves both account balances unchanged. |
| `invalidAmountsAreRejectedAndLogged` | Negative, zero, or malformed amounts are rejected and recorded appropriately. |
| `customersCannotSeeOrMoveAnotherUsersMoney` | Ownership rules prevent account access and unauthorized source movements. |
| `customerCanTransferToAnotherCustomerAndBothCanSeeTheTransaction` | Customer-to-customer transfer succeeds and each party sees the authorized history row. |
| `failedAttemptsAgainstAnotherCustomerDoNotPolluteTheirStatement` | A failed request by one customer does not create a fabricated row in another customer's statement. |
| `customersReceiveGenericErrorForFrozenTransferDestination` | A customer cannot infer destination status from transfer error text. |
| `unknownAndWrongPasswordsHaveSameMessageAndFailuresLockForOneMinute` | Unknown-user and wrong-password failures share a generic response; repeated attempts lock the login. |
| `loginLockoutSurvivesAuthServiceRestartAndAuditDoesNotStoreUnknownInput` | Login failures persist through service recreation without storing an attempted secret or unknown username. |
| `usernamesAreCaseInsensitiveAndDuplicateCaseVariantsAreRejected` | Normalized usernames cannot be registered twice under case variants. |
| `customerCannotSearchAnotherUsersTransactionId` | Transaction lookup does not disclose another customer's transaction. |
| `concurrentDepositsDoNotLoseUpdates` | Concurrent deposits preserve every committed amount. |
| `thousandConcurrentDepositsPreserveEveryUpdate` | A 1,000-operation concurrent workload produces the exact expected balance and ledger total. |
| `doubleEntryLedgerBalancesAndAccountBalancesReconcile` | Each committed movement has balanced postings and account balances match ledger net balances. |
| `reconciliationFindsBalanceDriftAndIsAdminOnly` | Reconciliation detects an injected balance variance and rejects a customer request. |
| `versionedLedgerMigrationBackfillsExistingTransactions` | A legacy database is migrated and historical entries are backfilled once. |
| `transactionHistoryPagesRetainFiltersAndStableOrdering` | Bounded pages preserve filters and deterministic ordering. |
| `transactionLimitsApplyPerMovementAndPerDay` | Per-transaction and daily caps reject excess movement. |
| `concurrentServiceInstancesCannotExceedDailyLimit` | Shared database locking enforces daily limits across separate service objects. |
| `oppositeDirectionTransfersUseOrderedLocksAndPreserveMoney` | Concurrent A→B and B→A transfers complete without a JVM deadlock and conserve total value. |
| `interruptedAccountLockWaitRestoresInterruptStatus` | Interrupting a blocked lock waiter returns promptly and preserves the interrupt flag. |
| `adminCanChangeStatusAndInactiveAccountsRejectOperations` | Admin status transitions are audited and non-active accounts reject money operations. |
| `parallelWithdrawalsCannotSpendTheSameBalanceTwice` | Simultaneous withdrawals accept only the amount supported by the starting balance. |
| `depositCannotOverflowDatabaseBalancePrecision` | A movement that exceeds the database balance limit is rejected before commit. |
| `lockTimeoutIsRetriedOnceThroughTheInjectedAccountRepository` | A transient H2 lock-timeout path retries once through the injected repository. |
| `dateStatusAndAdminReportsFilterTransactionHistory` | Report counts and rows respect date and status filters and admin authorization. |
| `passwordCanBeChangedAndOnlyTheNewPasswordWorks` | Password change invalidates the old secret and accepts the new one. |
| `configuredAdminPasswordReplacesExistingSeed` | Explicit configured admin credentials replace the demo seed. |
| `fileDatabaseRetainsAccountsAndHistoryAfterReopen` | Durable account and transaction data survive database reopen. |
| `sampleSeedIsIdempotentAndIncludesOpeningHistory` | Re-running sample seed does not reset balances or duplicate opening history. |

## AdvancedFeaturesTest

| Test | Scenario and expected result |
| --- | --- |
| `concurrentIdempotencyReplaysDepositWithdrawalAndTransferExactlyOnce` | Concurrent retries for deposit, withdrawal, and transfer produce one committed movement each. |
| `adminIssuedPasswordResetTokenIsSingleUseAndChangesCredentials` | Admin-issued hashed reset code changes the password once and is audited. |
| `expiredPasswordResetCodeIsRejected` | An expired reset code cannot change credentials. |
| `profileDisplayNameIsValidatedPersistedAndAudited` | A display name is validated, persisted across AuthService instances, and audited. |
| `profileMigrationBackfillsMissingNamesForExistingUsers` | Migration 5 fills profile rows for existing users and records the version once. |
| `idempotencyKeyCannotBeReusedForDifferentRequestAndFailureIsNotDuplicated` | Conflicting reuse is rejected and retries do not duplicate failures. |
| `fraudRulesCreatePersistentLargeRapidFailureAndWithdrawalAlerts` | Enabled thresholds create persisted alerts for suspicious patterns. |
| `fraudRiskScoreCombinesEnabledRulesAndAdminChangesPersist` | Weighted score is capped, rule settings survive service recreation, and admin changes are audited. |
| `fraudAlertReviewIsAdminOnlyAndEveryChangeIsAudited` | Customers cannot review alerts; each authorized review is appended to the audit history. |
| `sqlBackupRestoresBalancesAndTransactionHistoryToAnEmptyDatabase` | Backup verification and restore preserve records, detect corruption, and refuse a non-empty target. |
| `analyticsReflectTransactionsAndOnlyIncludeOwnedAccountsForCustomers` | Analytics reflect persisted transactions and are scoped to the customer. |
| `pdfStatementsAndReceiptsContainAuthorizedTransactionData` | PDF statements and receipts include correct balances and authorized transaction details. |
| `csvExportEscapesFieldsAndPreservesExactMoney` | CSV preserves exact decimal values, quotes delimiters/newlines, and neutralizes spreadsheet formula prefixes. |
| `excelExportsAreReadableKeepExactMoneyAndStoreUntrustedValuesAsText` | XLSX workbooks reopen successfully, preserve large decimal amounts exactly as text, and never interpret untrusted descriptions as formulas. |
| `liveMonitoringShowsInFlightWorkerAndPersistentTotals` | A held in-flight operation appears in monitoring with measured activity and persisted totals. |

## WebBankingAppTest

| Test | Scenario and expected result |
| --- | --- |
| `browserRegistrationFormCreatesCustomerAndReportsDuplicateNames` | Web registration creates a customer and gives a clear duplicate-name response. |
| `changingPasswordRevokesOtherBrowserSessions` | Password change keeps the current session and invalidates other sessions for that customer. |
| `idleBrowserSessionExpiresAndIsRemovedFromTheSessionMap` | Idle sessions are removed and cannot access the signed-in dashboard. |
| `browserProvidesMonitoringAnalyticsPdfAndExactlyOnceMoneyActions` | Web handlers cover monitoring, analytics, statement pagination, PDF/CSV/XLSX downloads, fraud review/export, reversals, password recovery, and idempotency. |
| `liveWebServerSupportsRegistrationAndSignedInDashboardOverHttp` | Live TCP HTTP smoke test registers and signs into the server, then verifies the admin dashboard and monitoring API expose real fraud-alert risk scores. |

## Opt-in UI integration tests

`BrowserE2EIT.browserCanRegisterOpenAccountConfirmDepositAndEditProfile` drives real Chrome through registration, login, first account opening with PIN, dashboard balance visibility, deposit cancellation/confirmation, responsive navigation, and profile editing. It verifies that cancellation leaves both the persisted balance and transaction history unchanged, then confirms the deposit once. The 2026-11-22 browser-enabled profile passed and also loaded the scheduled-transfer page.

`BankingDesktopUiIT.customerCanRegisterSignInAndUpdateProfileFromJavaFx` drives the actual JavaFX application through registration, sign-in, deposit cancellation and confirmation, XLSX statement export and workbook verification, and display-name editing. It passed under the `desktop-e2e` profile.

See the [captured UI E2E results](ui-e2e-results.md) for exact outcomes.

## Manual GUI checks

The [UI smoke checklist](ui-smoke-checklist.md) covers visual review and manual workflows not included in the automated scenarios. `BankingDesktopUiIT` drives JavaFX registration, sign-in, deposit confirmation/cancellation, statement export, and profile screens. `BrowserE2EIT` drives customer registration, account opening, deposit confirmation/cancellation, and profile editing in Chrome. Both integration tests passed in the combined-profile run. Captured outcomes are recorded in [UI E2E results](ui-e2e-results.md). The [JavaFX sign-in screenshot](screenshots/javafx-login.png) documents the rendered application screen.
