# Quality Improvement Roadmap — 2.0.5

## Current baseline

The current project already contains the core banking features listed in the evaluation: concurrent money operations, ordered account locking, idempotency, a double-entry ledger, reconciliation, transaction limits, pagination, JDBC pooling, migrations, verified backup/restore, reversals, fraud scoring, live monitoring, PDF/CSV/XLSX exports, password recovery, audit-event storage, browser and JavaFX interfaces, and dark/light themes. Keep these implementations and extend their tests; do not rebuild them.

2.0.5 verification (2026-11-22): `mvnw.cmd verify` passed all 66 unit tests; `-Pbrowser-e2e verify` passed those tests plus one Chrome workflow; `-Pdesktop-e2e verify` passed those tests plus one JavaFX workflow. JaCoCo from the final unit-test run reports 70.84% line and 49.85% branch coverage. The profiles are run separately and cover representative workflows rather than every page. Earlier roadmap items remain future work unless described as completed in the 2.0.5 feature matrix.

Status terms: **Implemented** means the behavior is present and should receive regression protection; **Partial** means a related capability or narrow test exists but the requested breadth is missing; **Gap** means no corresponding implementation or test is documented.

## Ranked delivery order

These ranks follow the evaluator's twelve headline concerns. The backend integrity and security cases are included in ranks 4 and 5 because money consistency and access control need proof before broader load claims.

| Rank | Priority | Work package | Exit criteria |
|---:|---|---|---|
| 1 | P0 | JavaFX interaction coverage | Exercise all tabs, customer money flows, transfer confirm/cancel, admin fraud actions, reversal, PDF/XLSX export, and errors in JavaFX; assert persisted results. |
| 2 | P0 | Coverage targets | Add meaningful tests until overall instruction coverage is at least 80%, branch coverage at least 70%, and JavaFX coverage materially improves; publish the fresh JaCoCo report. |
| 3 | P0 | Browser end-to-end coverage | Automate customer and administrator journeys, links, filters, refresh/back navigation, expired sessions, and all state-changing forms in a real browser. |
| 4 | P0 | Security and failure verification | Complete the security matrix below, including CSRF/XSS, session, export authorization, HTTPS, headers, corrupted backup, interrupted transaction, and rollback cases. Fix any confirmed vulnerabilities before release. |
| 5 | P0 | Multiple-instance/data-integrity proof | Race deposits, withdrawals, transfers, reversals, and account freeze across independent service instances; assert balances, history, ledger, and reconciliation remain consistent. |
| 6 | P1 | Large-data and database performance | Benchmark 10,000+ transactions, pagination and analytics, database response under contention, worker saturation, and memory use; record repeatable baselines. |
| 7 | P1 | JavaFX usability/accessibility | Improve notifications, shortcuts, focus navigation, resize behavior, small-window layout, and consistent export/confirmation feedback. |
| 8 | P1 | Administrator audit viewer | Add an administrator-only searchable/filterable view of persisted security and administrative events with authorization tests. |
| 9 | P1 | Responsive/accessibility verification | Test phone/tablet/desktop breakpoints, both themes' contrast, keyboard operation, and screen-reader chart summaries. |
| 10 | P2 | Screenshots | Capture authenticated browser, JavaFX dashboard, admin, fraud, monitoring, PDF statement, and Excel export screens; keep them in the project docs. |
| 11 | P1 | Static and dependency analysis | Remove the JavaFX unchecked-operation warning; add static analysis and automated dependency vulnerability checks to the build. |
| 12 | P2 | Deployment and troubleshooting docs | Complete reproducible install/run/deploy, test-profile, configuration, backup, HTTPS, troubleshooting, limitations, and future-scope instructions. |

## Complete checklist with assigned priorities

### Backend and banking

| ID | Priority | Item and current status | Next action |
|---|---|---|---|
| B1 | P0 | Database failure/recovery tests — Partial | Inject connection loss, SQL errors, commit/rollback failures, and recovery/reopen scenarios; assert no partial money or ledger changes. |
| B2 | P0 | Simultaneous transactions across application instances — Partial | Expand current multi-service reversal/daily-limit coverage to same-account deposits, withdrawals, and transfers across independent service objects. |
| B3 | P0 | Reversal edge cases — Partial | Cover every reversible type, insufficient reversal balance, frozen/inactive accounts, concurrent duplicate requests, and failed reversal atomicity. |
| B4 | P0 | Ledger integrity after interrupted transactions — Gap | Interrupt/fail between each write boundary; assert either all balance/history/posting rows commit or none do. |
| B5 | P0 | Backup restore after simulated corruption — Partial | Retain existing corruption rejection test; add corrupted dump, truncated file, restore failure, and post-failure target usability checks. |
| B6 | P1 | Database query performance benchmarks — Gap | Measure statement, reconciliation, and analytics queries at realistic row counts with reproducible parameters. |
| B7 | P0 | Transaction isolation and locking review — Partial | Document isolation level and lock order; review every read-modify-write path and test transfer/deposit/withdraw/reversal races. |
| B8 | P1 | Configurable transaction timeout policies — Partial | Preserve H2 lock timeout and retry behavior; expose validated, documented operation/lock timeout settings and verify timeout error classification. |
| B9 | P0 | Account freeze during concurrent transactions — Gap | Race freeze/deactivation against deposit, withdrawal, transfer, and reversal; define the commit boundary and assert a consistent outcome. |
| B10 | P1 | Automated ledger integrity verification — Partial | Keep admin reconciliation; add a configurable scheduled/startup check or health report that alerts on drift without mutating records. |
| B11 | P2 | Transaction archival and retention — Gap | Design immutable archival/export, retention configuration, restore/search behavior, and legal/audit safeguards before any purge path. |
| B12 | P0 | BigDecimal consistency — Implemented | Keep `BigDecimal`/`DECIMAL(19,2)` throughout; add a regression/static scan that rejects floating-point money conversions. |

### Security and authentication

| ID | Priority | Item and current status | Next action |
|---|---|---|---|
| S1 | P0 | Automated penetration/security testing — Gap | Add repeatable security checks for authentication, authorization, request parsing, sessions, and exports; run on each release build. |
| S2 | P0 | Session fixation/hijacking tests — Partial | Verify IDs rotate after authentication, cookies cannot be replayed after logout/password change, and forged/expired IDs are rejected. |
| S3 | P0 | CSRF coverage for every state-changing endpoint — Partial | CSRF checks already guard POST handling; enumerate every POST route and test missing, invalid, and cross-session tokens. |
| S4 | P0 | XSS/HTML injection tests — Partial | Inject HTML/script payloads into profile names, notes, search, and report filters; assert safe output in pages and exports. |
| S5 | P0 | Security-header verification — Partial | Headers are configured; assert CSP, frame, MIME sniffing, and referrer policies on HTML and error responses. |
| S6 | P0 | HTTPS deployment testing — Gap | Start with a test keystore; verify TLS handshake, secure cookie flags, redirect/binding policy, and startup failures for invalid configuration. |
| S7 | P1 | Administrator activity audit viewer — Gap | Build the role-protected event viewer with date/actor/event filters and tests for customer denial and audit-data redaction. |
| S8 | P1 | Expired reset-token cleanup — Partial | Expired tokens are rejected and stale rows are removed during issuance; add scheduled/bounded cleanup and test storage remains bounded. |
| S9 | P1 | Configurable account lockout policies — Gap | Move failure threshold and lock duration into validated configuration; test persistence, restart, boundary timing, and admin recovery. |
| S10 | P0 | Unauthorized PDF/CSV/XLSX download tests — Partial | For each document route, test anonymous, wrong-owner, customer/admin, and tampered-filter access with no data leakage. |
| S11 | P1 | Dependency vulnerability scanning — Gap | Add an automated Maven dependency audit with a documented severity policy and repeatable CI output. |
| S12 | P2 | Optional administrator MFA — Future/optional | Add TOTP enrollment, recovery codes, rate limits, and audited revocation only after the security test foundation is in place. |

### Browser UI

| ID | Priority | Item and current status | Next action |
|---|---|---|---|
| W1 | P0 | Comprehensive browser E2E — Partial | Expand the current one-customer-path Chrome test into the user and admin workflows below. |
| W2 | P1 | Every dashboard navigation link — Gap | Browser-test every visible link/menu action for correct destination, role visibility, and browser history. |
| W3 | P0 | Every customer transaction workflow — Partial | Cover open account, deposit, withdraw, transfer, cancel/confirm, idempotent retry, statement filters/pages, receipt, and exports. |
| W4 | P0 | Every administrator workflow — Gap | Cover account status, reconciliation, reports, reversal, fraud review/rules, audit access, password reset, and exports. |
| W5 | P1 | Transaction table with larger datasets — Gap | Render and navigate a seeded 10,000+ row history without loading all rows into the browser. |
| W6 | P1 | Bulk/combined transaction filtering — Partial | Verify combined account/date/status/search filters, reset behavior, and correct pagination totals. |
| W7 | P2 | Transaction sorting — Gap | Add sortable columns with stable secondary ordering and accessible sort state. |
| W8 | P1 | Mobile navigation — Partial | Test the existing responsive styles at phone widths and improve any navigation overflow or inaccessible controls. |
| W9 | P1 | Tablet-sized layouts — Gap | Add browser viewport checks at common tablet breakpoints for dashboards, forms, tables, and charts. |
| W10 | P1 | Dark-mode contrast — Partial | Audit text, status colors, controls, charts, and focus states in both themes against contrast targets. |
| W11 | P2 | Keyboard-accessible chart interactions — Gap | Make chart summaries/actions reachable by keyboard; provide equivalent tabular controls for data exploration. |
| W12 | P2 | Screen-reader chart accessibility — Gap | Add descriptive labels, summaries, and data tables for every chart; test announcements with an accessibility checker. |
| W13 | P1 | Consistent form validation — Partial | Align client/server messages and field-level errors for invalid, missing, over-limit, and authorization-failed input. |
| W14 | P1 | Refresh/back-button behavior — Gap | Verify POST/redirect/get, duplicate-submit prevention, retained filters, logout, and refresh behavior. |
| W15 | P1 | Expired-session redirects — Partial | Session expiration is unit-tested; add real-browser redirect, notice, and post-expiry data protection checks. |
| W16 | P1 | Custom 404/500 pages — Gap | Add user-friendly error pages that avoid stack traces/secrets and retain the security headers. |

### JavaFX desktop UI

| ID | Priority | Item and current status | Next action |
|---|---|---|---|
| J1 | P0 | Expanded JavaFX interaction testing — Partial | Extend the real-Stage test into the scenarios below and assert both UI feedback and database state. |
| J2 | P0 | All tabs and navigation — Gap | Select every role-visible tab and verify controls load, refresh, and remain role-scoped. |
| J3 | P0 | All account operations — Partial | Exercise create/list/details/status and customer deposit/withdraw/transfer flows, including invalid and rejected operations. |
| J4 | P0 | Transfer confirmation and cancellation — Gap | Verify cancel changes nothing; confirm once changes both accounts and history exactly once. |
| J5 | P1 | Administrator fraud management — Gap | Test alert filtering, review, rule enable/weight changes, and export in the desktop monitor. |
| J6 | P0 | Transaction reversal — Gap | Test authorized reversal, confirmation/cancel, duplicate reversal, and resulting balances/ledger. |
| J7 | P0 | JavaFX Excel and PDF exports — Partial | XLSX export is now exercised; add PDF statement and receipt UI tests and verify document contents. |
| J8 | P1 | Desktop error notifications — Partial | Standardize errors and success feedback, preserve actionable validation text, and test representative failures. |
| J9 | P2 | Keyboard shortcuts — Gap | Add documented shortcuts for navigation and common safe actions; never bypass confirmation or authorization. |
| J10 | P1 | Window resizing — Gap | Test minimum, maximized, and resized windows for clipping, table visibility, and usable dialogs. |
| J11 | P1 | Small-screen desktop layout — Gap | Verify the minimum supported window and compact displays; adapt split panes/tables where needed. |
| J12 | P1 | Desktop accessibility and focus navigation — Gap | Define focus order, visible focus, accessible names, keyboard-only actions, and contrast for controls/charts. |

### Testing and code quality

| ID | Priority | Item and current status | Next action |
|---|---|---|---|
| Q1 | P0 | Overall instruction coverage ≥80% — Gap | Raise coverage with missing behavior tests, not tests that execute code without assertions. |
| Q2 | P0 | Branch coverage ≥70% — Gap | Prioritize untested failure, authorization, timeout, and UI branches; publish fresh coverage. |
| Q3 | P0 | JavaFX coverage increase — Partial | Add interaction coverage for tabs, admin/customer actions, errors, and export paths. |
| Q4 | P0 | More real-browser E2E scenarios — Partial | Add customer, admin, session-expiry, filtering, and export flows to the Chrome profile. |
| Q5 | P0 | Administrator workflow integration tests — Gap | Cover complete admin workflows against a real in-memory database and browser/JavaFX entry points. |
| Q6 | P0 | Negative security tests — Partial | Add per-route authorization, CSRF, XSS, session replay, and download privacy cases. |
| Q7 | P1 | Large-dataset testing — Gap | Add deterministic 10,000+ record fixtures for pagination, reports, and analytics. |
| Q8 | P1 | Performance regression tests — Gap | Establish bounded, environment-tolerant thresholds for query latency and concurrent throughput. |
| Q9 | P0 | Automated regression testing — Partial | Maven test/verify is available; add CI to run unit tests, static checks, and selected integration profiles on changes. |
| Q10 | P1 | JavaFX unchecked/unsafe compiler warning — Gap | Replace raw/unchecked collections or localize and justify the generic conversion; require warning-free compile. |
| Q11 | P1 | Static code analysis — Gap | Add a focused Java analyzer and enforce findings in CI with a documented baseline. |
| Q12 | P1 | Dependency vulnerability checks — Gap | Add the same automated dependency scan as S11; implement it once and reference it from both sections. |

### Performance and capacity

| ID | Priority | Item and current status | Next action |
|---|---|---|---|
| P1 | P1 | 10,000+ transaction records — Gap | Seed realistic indexed data and record latency, heap, and correctness at increasing sizes. |
| P2 | P1 | Pagination at scale — Gap | Test first/middle/last pages and filters at 10k+ rows; preserve stable order and bounded query time. |
| P3 | P1 | Analytics with large datasets — Gap | Benchmark aggregation queries and ensure the UI requests bounded windows rather than full history. |
| P4 | P1 | Database under concurrent workloads — Partial | Extend the 1,000-deposit tests to mixed operations and multiple service instances; capture DB latency and failures. |
| P5 | P2 | Memory during stress tests — Gap | Sample heap and thread counts during sustained loads; assert bounded queues/maps and no unbounded report accumulation. |
| P6 | P1 | Executor shutdown and graceful termination — Gap | Verify stop rejects new work, drains or cancels pending work within a deadline, and closes database resources safely. |
| P7 | P1 | Worker-pool saturation — Gap | Exercise bounded saturation/rejection behavior and verify UI/API requests fail clearly without silent task loss. |
| P8 | P1 | Performance regression comparisons — Gap | Store environment-tagged benchmark baselines and compare trends; avoid brittle absolute timings in ordinary CI. |

### UI/UX polish

| ID | Priority | Item and current status | Next action |
|---|---|---|---|
| U1 | P2 | Consistent icons in both interfaces — Gap | Add a restrained, consistent icon set with accessible text labels; do not add decoration that obscures meaning. |
| U2 | P1 | Dashboard hierarchy — Partial | Validate key balances, pending work, risk, and actions are ordered clearly in both interfaces. |
| U3 | P1 | Transaction-table readability — Partial | Improve date/amount alignment, status distinctions, truncation, empty/loading states, and dense-table navigation. |
| U4 | P1 | Processing feedback — Partial | Ensure every async action shows busy state, prevents duplicate submission, and reports completion/failure. |
| U5 | P1 | Fraud-alert prioritization — Partial | Emphasize severity/score/review status consistently without hiding lower-risk alerts or relying only on color. |
| U6 | P1 | Sensitive administrator-action confirmation — Partial | Confirm freeze/deactivate, rule changes, and reversal with a clear impact summary and safe cancel path. |
| U7 | P1 | Modal and notification consistency — Partial | Use consistent titles, actions, focus trapping, keyboard behavior, and non-blocking success notifications. |
| U8 | P1 | Contrast in both themes — Partial | Run a contrast audit across components, statuses, tables, charts, and focus indicators. |
| U9 | P2 | Consistent rupee formatting — Partial | Standardize `₹` currency display while preserving exact `BigDecimal` values and locale-independent stored amounts. |
| U10 | P1 | Responsive common resolutions — Partial | Exercise phone, tablet, laptop, and minimum desktop dimensions and fix clipping/overflow. |
| U11 | P2 | Screenshots of all major screens — Gap | Complete the screenshot set in section D below using representative, non-sensitive demo data. |

### Documentation and presentation

| ID | Priority | Item and current status | Next action |
|---|---|---|---|
| D1 | P2 | Authenticated browser dashboard screenshot — Gap | Capture a customer dashboard with seeded demo data and no credentials/secrets. |
| D2 | P2 | JavaFX dashboard screenshot — Gap | Capture the signed-in customer dashboard at a documented window size. |
| D3 | P2 | Administrator functionality screenshot — Gap | Capture account/report/reconciliation controls with non-sensitive sample values. |
| D4 | P2 | Fraud-detection screenshot — Gap | Show a real generated alert, score, status, and review controls. |
| D5 | P2 | Transaction-monitoring screenshot — Gap | Show live or captured real metrics, threads, and transaction states. |
| D6 | P2 | PDF statement screenshot — Gap | Render a generated statement page and verify legibility before capture. |
| D7 | P2 | Excel export screenshot — Gap | Show the generated workbook opened with exact decimal strings and safe text fields. |
| D8 | Implemented | Actual performance results | Keep the environment, command, workload, and caveat documented; refresh only when the benchmark changes. |
| D9 | Implemented | Actual test coverage results | Keep the JaCoCo report synchronized with the most recent full test run. |
| D10 | P1 | Detailed test execution instructions — Partial | Document default tests, browser/desktop profiles, JDK/browser prerequisites, environment workarounds, and expected results. |
| D11 | P1 | Installation and deployment instructions — Partial | Document clean install, environment variables, HTTPS keystore setup, backups, and safe demo-vs-deployment configuration. |
| D12 | P1 | Troubleshooting guide — Gap | Add common database, JavaFX, browser-driver, TLS, port, and authentication-lockout symptoms with safe remedies. |
| D13 | Implemented | Known limitations | Preserve current single-node/H2, external-cash deposit, in-memory session, and lockout trade-off disclosures. |
| D14 | Implemented | Future scope | Preserve MFA, external reset delivery, cross-browser CI, encrypted/off-site backup, and distributed deployment items. |

## Definition of done

1. Existing core behavior remains intact; new tests prove both successful and rejected paths.
2. No test uses hardcoded/fake banking results when it can assert actual service/database output.
3. Money, history, and ledger invariants are checked after concurrency and recovery scenarios.
4. The full standard regression suite and selected browser/JavaFX profiles pass from a clean checkout.
5. Coverage reports, benchmark results, screenshots, setup instructions, known limitations, and the final ZIP all match the tested source revision.
6. MFA and any destructive archival/purge policy remain optional until security and retention design is reviewed.
