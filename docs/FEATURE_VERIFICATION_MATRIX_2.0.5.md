# Banking Simulator 2.0.5 Feature Verification Matrix

Audit basis: source review of the 74 Java production files, route/service/DAO/schema tracing, Maven test suite, and the browser and JavaFX integration profiles available in this project. `VERIFIED WORKING` means the relevant source-to-persistence path and the covered workflows ran successfully; it does not imply production readiness or exhaustive testing of every possible input.

| Feature | UI Present | Backend Present | Database Connected | Fully Functional | Tests Passed |
|---|---|---|---|---|---|
| Registration, login, password hashing and lockout | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Savings/current account opening; first-account PIN; account details and closure | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Balance visibility eye toggle | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Send Money: recipient check, PIN, limits, idempotency, atomic transfer and history | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Deposit and withdrawal | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Transaction search, filtering, sorting, pagination, CSV/PDF/XLSX export | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Beneficiary add, verify, search, nickname edit and delete | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Favorite beneficiary flag | NOT IMPLEMENTED | NOT IMPLEMENTED | NOT IMPLEMENTED | NOT IMPLEMENTED | NOT TESTED |
| Fixed deposits and premature closure | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Recurring deposits and installments | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | VERIFIED WORKING |
| Scheduled transfers and automatic recurring-payment execution | NOT IMPLEMENTED | NOT IMPLEMENTED | NOT IMPLEMENTED | NOT IMPLEMENTED | NOT TESTED |
| UPI simulator: ID, payment, QR and collect approve/decline | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Bill payment and recharge categories, saved billers and history | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Debit card controls and simulated forex | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Credit card application, approval, spending and bill payment | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | VERIFIED WORKING |
| Loans, EMI calculation, applications and admin approval | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | VERIFIED WORKING |
| Insurance application and policy simulation | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | VERIFIED WORKING |
| Mutual funds and SIP simulation | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | VERIFIED WORKING |
| Dashboard analytics and recent activity | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Notifications and preferences | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | PARTIALLY WORKING |
| Profile update, password/PIN changes, PIN lockout and secure reset | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING |
| Login history and user-managed active-session controls | PARTIALLY WORKING | PARTIALLY WORKING | PARTIALLY WORKING | PARTIALLY WORKING | PARTIALLY WORKING |
| Admin customer/account controls, approvals, monitoring and audit | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | VERIFIED WORKING |
| Console interface workflow | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | NOT TESTED |
| JavaFX account/PIN opening, deposit confirmation, profile, balance toggle and XLSX export | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | VERIFIED WORKING |
| Web registration, account opening/PIN, balance toggle, deposit and profile | VERIFIED WORKING | VERIFIED WORKING | VERIFIED WORKING | PARTIALLY WORKING | VERIFIED WORKING |

## Scope notes

- Dedicated web routes exist for the major modules listed above. JavaFX and console interfaces remain supported but do not expose every web module.
- Unit/integration tests exercise service and persistence workflows; the browser test covers registration, first account opening with PIN, balance masking, deposit confirmation, responsive navigation, and profile editing. The JavaFX integration test covers account opening/PIN, deposits, profile, balance toggle, and XLSX export. The browser test also confirms Send Money renders and captures dashboard, Send Money, and transaction-search screenshots. Neither UI test automates every page/module.
- `PARTIALLY WORKING` records requested gaps or workflows that are only partly covered. In particular, the application has no scheduled-transfer engine, beneficiary favorite flag, live bank/payment rails, or automated recurring-payment scheduler.
- Simulated UPI, insurance, forex, card, and investment behavior is local demonstration logic and is not a financial-provider integration.
