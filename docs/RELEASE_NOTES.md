# Release Notes — Banking Simulator 2.0.6

## Release decision
**NO-GO for the complete master-prompt acceptance criteria.** This is an educational/local demonstration candidate, not production banking software. Implemented changes built and the recorded test profiles passed, but several requirements remain partial or absent.

## Changes
- Added durable one-time and recurring beneficiary transfers, backend PIN checks, execution history, pause/resume/cancel/edit, and restart-safe processing.
- Added beneficiary favorites, active/inactive controls, configurable daily limits, and shared backend enforcement.
- Made bill payment, credit-card payment, loan disbursement/repayment, insurance premium, forex, and mutual-fund record changes atomic with the associated account movement.
- Added browser scheduled-transfer management and service tests for schedule runs, limits, idempotency and rollback.
- Updated project version and release documentation.

## Verification
- Clean Maven verify: 70 unit tests passed; 0 failures, errors or skips.
- Browser profile: 70 unit tests plus 1 Chrome integration test passed. It renders the scheduled-transfer page but does not submit a schedule.
- JavaFX profile: 70 unit tests plus 1 JavaFX integration test passed.
- JaCoCo clean unit run: 50.95% instruction, 41.14% branch, 56.48% line, 60.93% method, 88.43% class coverage.
- Executable JAR demo completed concurrent movement, overdraft-race and ledger checks. Measured outcome is recorded in test-results.txt.

## Limitations
Schedule management is browser-only; console/JavaFX do not expose equivalent pages. Login-history/session controls, notification preferences, RD automation, and parts of card/loan/insurance lifecycles remain incomplete. No dependency vulnerability scan or external penetration test was run.
