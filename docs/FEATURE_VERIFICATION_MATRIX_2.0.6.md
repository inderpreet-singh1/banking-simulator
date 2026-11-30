# Banking Simulator 2.0.6 Feature Verification Matrix

Evidence: source/route/service/DAO/schema review; clean unit suite; separate browser and JavaFX profiles; runnable-JAR demo. “VERIFIED WORKING” means the tested implemented scope, not exhaustive coverage or production readiness.

| Feature | UI Present | Backend Present | Database Connected | Fully Functional | Tests Passed |
|---|---|---|---|---|---|
| Registration, salted password hashing, login and lockout | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Savings/current accounts, account numbers and first-account PIN | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Balance visibility | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Send Money, PIN/ownership checks, ledger and idempotency | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Deposit, withdrawal and account statements | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Transaction search, filtering, sorting, paging and CSV/PDF/XLSX export | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Beneficiary create/verify/search/edit/delete | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Beneficiary favorite, active toggle and per-day limits | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Scheduled/recurring beneficiary transfers and run history | VERIFIED WORKING (web) | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING for supported types | VERIFIED WORKING (service); route render only |
| Scheduled management in JavaFX and console | NOT IMPLEMENTED | VERIFIED WORKING (shared executor) | VERIFIED WORKING | PARTIALLY WORKING | NOT TESTED |
| Fixed deposits and atomic premature closure | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Recurring deposits, installments and maturity automation | PARTIALLY WORKING | PARTIALLY WORKING | PARTIALLY WORKING | PARTIALLY WORKING | PARTIALLY WORKING |
| UPI simulator and atomic collect processing | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Bill payment and saved billers | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING for provided categories | PARTIALLY WORKING |
| Debit/credit cards and forex product lifecycles | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | PARTIALLY WORKING |
| Loan application, disbursement, repayment and early payoff | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | PARTIALLY WORKING |
| Insurance application/premium and lifecycle | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | PARTIALLY WORKING |
| Mutual funds, SIP and simulated investment history | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | PARTIALLY WORKING |
| Dashboard analytics and recent activity | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Notifications/preferences | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | PARTIALLY WORKING |
| Profile, password/PIN changes and reset | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING for provided flows | VERIFIED WORKING |
| User-managed login history/session termination | PARTIALLY WORKING | PARTIALLY WORKING | PARTIALLY WORKING | PARTIALLY WORKING | PARTIALLY WORKING |
| Admin roles, approvals, monitoring and audit | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | PARTIALLY WORKING |
| Browser, JavaFX and console module parity | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | VERIFIED WORKING for representative flows |

The clean suite passed 70 tests. Browser and JavaFX profiles each passed one representative integration test and each reran the unit suite. Schedule service tests cover one-time execution, restart duplicate protection, recurring pause/resume/cancel and failure history, beneficiary limits, and injected bill-persistence rollback. See TEST_RESULTS_2.0.6.md. Simulated services do not connect to providers.
