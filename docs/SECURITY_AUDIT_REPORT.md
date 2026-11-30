# Security Audit — Banking Simulator 2.0.6

## Scope
Manual source and test review of the Java application, data access, web routes, sessions and changed money paths. This is not a penetration test, independent cryptographic review, dependency CVE scan or production security certification.

## Controls observed
- Passwords and transaction PINs use salted hashes; first account opening requires PIN setup.
- Backend ownership/role checks and parameterized SQL are present.
- Browser state-changing requests use CSRF validation and output is escaped.
- Sessions rotate at login, expire when idle and have per-user limits; they are process-local.
- Monetary calculations use BigDecimal and DECIMAL storage; account postings use database transactions and ledger entries.
- Supported actions use idempotency; scheduled runs use stable request keys and persistent history.
- 2.0.6 pairs bill, card, loan, insurance, forex and investment record updates with account movements.
- CVV is not stored.

## Residual risks
1. Documented demo credentials are unsafe for network exposure; configure unique secrets.
2. Without a keystore, browser service uses loopback HTTP; do not expose it to an untrusted network.
3. Scheduler/session state is single-process; no distributed scheduler, shared sessions or HA.
4. Clean-run coverage is 56.48% line and 41.14% branch; error paths and all screens are not covered.
5. No automated dependency scan, external penetration test or production deployment review was run.
6. No provider integration exists; do not use real funds or customer data.

## Assessment
**Local educational demonstration only. NO-GO for production and NO-GO for full master-prompt acceptance.**
