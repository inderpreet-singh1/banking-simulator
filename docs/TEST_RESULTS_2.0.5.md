# Test Results — 2.0.5

Tests were run on 2026-11-22 using the project Maven wrapper, JDK 26, Windows, H2, and Chrome 157 for browser automation. The project compiles for Java 17. These results describe this environment and these runs.

| Command | Result |
|---|---|
| `mvnw.cmd verify` | BUILD SUCCESS; 66 tests, 0 failures, 0 errors, 0 skipped; shaded JAR built |
| `mvnw.cmd -Pbrowser-e2e verify` | BUILD SUCCESS; 66 unit tests and 1 Chrome browser integration test passed |
| `mvnw.cmd -Pdesktop-e2e verify` | BUILD SUCCESS; 66 unit tests and 1 JavaFX integration test passed |
| `java -jar target/banking-simulator-2.0.5-all.jar --demo` | Exit 0; 210 concurrent transactions succeeded; overdraw race and ledger reconciliation passed |

The unit suite includes PIN enforcement/reuse, transfers and authorization, idempotency, transaction limits, transaction search/export, database migrations, FD/RD rollback and closure concurrency, UPI collect atomicity, and service-level workflows for banking expansion modules. The real-browser run covers registration, first account opening with PIN, balance masking, deposit confirmation/cancellation, responsive bottom navigation, and profile editing. The JavaFX run covers registration, first account opening with PIN, deposit confirmation/cancellation, spreadsheet export, profile editing, and its balance toggle. Neither run automates every module or every interface.

The demo's observed throughput is a single local run and is not a performance guarantee. The browser and desktop profiles were run separately and each reran the same 66 unit tests. The browser run initially exposed a missing dashboard selector; the account overview anchor was restored, and the subsequent browser profile passed.
