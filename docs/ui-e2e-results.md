# UI End-to-End Results — Banking Simulator 2.0.6

Captured 2026-11-22. Each profile reran the 70-test unit suite.

## Browser
.\mvnw.cmd -Pbrowser-e2e verify: BUILD SUCCESS. One Chrome integration test passed. It registers/logs in, opens an account with PIN, checks balance visibility, confirms/cancels a deposit, checks responsive navigation/profile editing, and loads Scheduled Transfers. It does not submit a schedule. Screenshots include dashboard, Send Money, transactions, and Scheduled Transfers under screenshots/.

## JavaFX
.\mvnw.cmd -Pdesktop-e2e verify: BUILD SUCCESS. One integration test passed for registration/login, first account/PIN flow, deposit confirmation/cancellation, XLSX statement export, profile and balance visibility.

These are representative paths, not exhaustive UI testing. Schedule processing is covered at service level.
