# Architecture and Data Diagrams — 2.0.5

These diagrams describe the shipped single-process simulator. Mermaid source renders in GitHub and common Markdown viewers.

## System architecture

```mermaid
flowchart LR
  Console[Console UI] --> Context[BankingContext]
  Web[Web UI] --> Context
  Desktop[JavaFX UI] --> Context
  Context --> Auth[AuthService]
  Context --> Banking[BankingService]
  Banking --> Fraud[FraudDetectionService]
  Banking --> Monitor[TransactionMonitor]
  Auth --> UserDao[UserDao]
  Banking --> AccountRepo[AccountRepository]
  AccountRepo --> AccountDao[AccountDao]
  Banking --> TransactionDao[TransactionDao]
  Banking --> LedgerDao[LedgerDao]
  Banking --> FraudAlertDao[FraudAlertDao]
  Fraud --> FraudRuleDao[FraudRuleDao]
  Auth --> AuditDao[SecurityAuditDao]
  UserDao --> Pool[H2 JDBC Connection Pool]
  AccountDao --> Pool
  TransactionDao --> Pool
  LedgerDao --> Pool
  FraudAlertDao --> Pool
  FraudRuleDao --> Pool
  AuditDao --> Pool
  Pool --> DB[(H2 Database)]
```

## Core class diagram

```mermaid
classDiagram
  class BankAccount {
    <<abstract>>
    +long accountNumber
    +String ownerUsername
    +BigDecimal balance
    +AccountStatus status
    +withdrawalFloor() BigDecimal
  }
  class SavingsAccount
  class CurrentAccount
  BankAccount <|-- SavingsAccount
  BankAccount <|-- CurrentAccount
  class AuthService {
    +register(username, password)
    +login(username, password) UserPrincipal
    +changePassword(user, current, next)
    +issuePasswordReset(username, admin) token
    +resetPassword(username, token, next)
  }
  class BankingService {
    +deposit(account, amount, actor)
    +withdraw(account, amount, actor)
    +transfer(source, destination, amount, actor)
    +statement(account, filters, actor) TransactionPage
    +reconcile(actor) ReconciliationReport
  }
  class AccountRepository {
    <<interface>>
  }
  class AccountDao
  AccountRepository <|.. AccountDao
  BankingService --> AccountRepository
  BankingService --> TransactionDao
  BankingService --> LedgerDao
  AuthService --> UserDao
  AuthService --> SecurityAuditDao
  class TransactionRecord
  class LedgerEntry
  class FraudAlert
  class FraudRuleConfig
  class FraudRuleDao
  class FraudAlertDao
  class UserPrincipal
  BankingService ..> TransactionRecord
  BankingService ..> LedgerEntry
  AuthService ..> UserPrincipal
  BankingService --> FraudDetectionService
  FraudDetectionService --> FraudRuleDao
  FraudDetectionService --> FraudAlertDao
  FraudDetectionService ..> FraudRuleConfig
  FraudDetectionService ..> FraudAlert
```

## Entity relationship diagram

```mermaid
erDiagram
  APP_USER ||--o{ BANK_ACCOUNT : owns
  APP_USER ||--o{ PASSWORD_RESET_TOKEN : recovers
  APP_USER ||--|| USER_PROFILE : has
  BANK_TRANSACTION ||--o{ LEDGER_ENTRY : posts
  FRAUD_ALERT ||--o{ FRAUD_ALERT_REVIEW : reviewed_as
  FRAUD_RULE_CONFIG ||--o{ FRAUD_RULE_AUDIT : changes
  APP_USER {
    string username PK
    string password_hash
    string role
  }
  USER_PROFILE {
    string username PK,FK
    string display_name
    timestamp updated_at
  }
  BANK_ACCOUNT {
    long account_no PK
    string owner_username FK
    string account_type
    decimal balance
    string status
  }
  BANK_TRANSACTION {
    string transaction_id PK
    long source_account
    long destination_account
    decimal amount
    string status
    string actor_username
    string idempotency_key
    timestamp created_at
  }
  LEDGER_ENTRY {
    long entry_id PK
    string posting_key UK
    string transaction_id FK
    long account_no FK
    string account_code
    string entry_side
    decimal amount
  }
  SECURITY_AUDIT_EVENT {
    long event_id PK
    string event_type
    string username
    string identity_hash
    timestamp created_at
  }
  FRAUD_ALERT {
    string alert_id PK
    string transaction_id FK
    string rule_code
    integer risk_score
    string review_status
  }
  FRAUD_RULE_CONFIG {
    string rule_code PK
    boolean enabled
    integer weight
    string updated_by
    timestamp updated_at
  }
  FRAUD_RULE_AUDIT {
    long audit_id PK
    string rule_code
    boolean enabled
    integer weight
    string changed_by
    timestamp changed_at
  }
  PASSWORD_RESET_TOKEN {
    string token_hash PK
    string username FK
    string issued_by
    timestamp expires_at
    timestamp consumed_at
  }
```

## Use cases

```mermaid
flowchart LR
  Customer([Customer]) --> Auth[Register and sign in]
  Customer --> Recovery[Reset password with one-time code]
  Customer --> Accounts[Open and view own accounts]
  Customer --> Money[Deposit, withdraw, and transfer]
  Customer --> History[Search and export statements]
  Admin([Administrator]) --> Monitor[Monitor live transactions and performance]
  Admin --> IssueReset[Issue expiring password reset code]
  Admin --> Review[Search, score, and review fraud alerts]
  Admin --> Rules[Enable rules and set risk weights]
  Admin --> Reports[Run reports and reconciliation]
  Admin --> Controls[Freeze accounts and reverse eligible transactions]
  Auth --> Service[Shared banking services]
  Recovery --> Service
  IssueReset --> Service
  Accounts --> Service
  Money --> Service
  History --> Service
  Monitor --> Service
  Review --> Service
  Rules --> Service
  Reports --> Service
  Controls --> Service
```

The audit identity hash may refer to an unknown login name, so the `username` shown in such an event is the fixed label `<unknown user>`; the raw attempted name is not persisted.

## Transfer sequence

```mermaid
sequenceDiagram
  actor Customer
  participant UI as Web/Console/JavaFX
  participant Service as BankingService
  participant DB as H2 transaction
  participant Monitor as TransactionMonitor
  Customer->>UI: Submit transfer + idempotency key
  UI->>Service: transfer(source, destination, amount, principal)
  Service->>DB: Begin transaction; check idempotency and limits
  Service->>DB: Lock accounts in account-number order
  Service->>DB: Validate ownership, status, and funds
  alt Valid transfer
    Service->>DB: Debit source; credit destination
    Service->>DB: Write SUCCESS history and balanced ledger postings
    Service->>DB: Commit
  else Validation or persistence failure
    Service->>DB: Roll back balance and ledger writes
    Service->>DB: Record FAILED history when possible
  end
  Service->>Monitor: Record outcome and duration
  Service-->>UI: Result or user-safe error
```

## Concurrent transaction workflow

```mermaid
flowchart TD
  Submit[UI submits request and idempotency key] --> Pool[ExecutorService worker]
  Pool --> Begin[Open JDBC transaction]
  Begin --> Replay{Request key already committed?}
  Replay -- Yes --> Return[Return prior result]
  Replay -- No --> Limit[Lock customer row and check transaction limits]
  Limit --> Order[Sort account numbers]
  Order --> Locks[Acquire striped locks and database row locks]
  Locks --> Validate[Validate ownership, status, and available funds]
  Validate -- Rejected --> Rollback[Rollback money changes]
  Rollback --> Failure[Record failed attempt and fraud signals]
  Validate -- Accepted --> Update[Update balances and append double-entry ledger]
  Update --> Commit[Commit transaction and history]
  Commit --> Fraud[Evaluate enabled fraud rules and persist risk alerts]
  Failure --> Metrics[Record timing and outcome metrics]
  Fraud --> Metrics
  Return --> Metrics
```

## Security architecture

```mermaid
flowchart LR
  Client[Console / browser / JavaFX] --> Session[Browser session + CSRF token]
  Client --> Auth[AuthService]
  Auth --> Hash[PBKDF2 password verification]
  Auth --> UserDAO[UserDao]
  Auth --> Audit[SecurityAuditDao]
  UserDAO --> DB[(H2: password hash + login failure state)]
  Audit --> DB
  Session --> Principal[Authenticated UserPrincipal]
  Principal --> ACL[Service role and ownership checks]
  ACL --> Banking[BankingService]
  Banking --> DAO[Account / transaction DAOs]
  DAO --> DB
  Web[Web server] --> TLS{Keystore configured?}
  TLS -- Yes --> HTTPS[HTTPS + Secure HttpOnly cookie]
  TLS -- No --> Local[Loopback HTTP for local demo]
  HTTPS --> Session
  Local --> Session
  Reset[Admin issues one-time reset code] --> HashOnly[SHA-256 token hash stored]
  HashOnly --> DB
  Reset --> Private[Deliver through verified private channel]
  Private --> Client
```

All browser requests are protected by the session's CSRF value on state-changing routes. Role checks and account ownership are enforced again in `BankingService`; hiding a control in a UI is never the only authorization check. Password reset codes are displayed once to the administrator, stored only as a hash, expire after 15 minutes, and cannot be reused. Web sessions are process-local; multi-node session revocation is outside this embedded single-node design.

## Backup verification and restore

```mermaid
sequenceDiagram
  actor Admin
  participant CLI as BankingApp
  participant DB as Configured H2
  participant Verify as Temporary verification database
  Admin->>CLI: --backup output.sql
  CLI->>DB: SCRIPT to staging file
  CLI->>Verify: Restore staged SQL into isolated database
  Verify->>Verify: Run schema migrations and ledger reconciliation
  Verify-->>CLI: Integrity report + SHA-256
  CLI->>CLI: Move verified staging file into destination
  Admin->>CLI: --restore input.sql
  CLI->>Verify: Verify input in isolation
  Verify-->>CLI: Balanced restore report
  CLI->>DB: Import only when configured DB is empty
```

## Database migration lifecycle

```mermaid
flowchart LR
  Start[Startup] --> Lock[Acquire schema migration lock]
  Lock --> Read[Read schema_version]
  Read --> Pending{Pending versions?}
  Pending -- No --> Ready[Application ready]
  Pending -- Yes --> Apply[Apply next migration transactionally]
  Apply --> Record[Record applied version and description]
  Record --> Pending
```

## Transaction lifecycle

```mermaid
stateDiagram-v2
  [*] --> Received
  Received --> IdempotencyCheck
  IdempotencyCheck --> PreviouslyCommitted: key and fingerprint match
  IdempotencyCheck --> Validation: new request
  PreviouslyCommitted --> [*]
  Validation --> Rejected: invalid, unauthorized, limited, or insufficient funds
  Validation --> Prepared: checks pass
  Prepared --> Committed: account, history, and ledger writes commit atomically
  Prepared --> Rejected: SQL or concurrency failure rolls back
  Rejected --> FailureRecorded: failed history is stored when possible
  Committed --> FraudEvaluated: enabled rules score committed movement
  FailureRecorded --> [*]
  FraudEvaluated --> [*]
```
