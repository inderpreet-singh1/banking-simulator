# Test Results — Banking Simulator 2.0.6

Run on 2026-11-22 in the supplied Windows environment.

| Command | Outcome |
|---|---|
| .\mvnw.cmd clean verify | BUILD SUCCESS; 70 unit tests passed, 0 failures/errors/skips |
| .\mvnw.cmd -Pbrowser-e2e verify | BUILD SUCCESS; 70 unit tests and 1 Chrome integration test passed |
| .\mvnw.cmd -Pdesktop-e2e verify | BUILD SUCCESS; 70 unit tests and 1 JavaFX integration test passed |
| java -jar target\banking-simulator-2.0.6-all.jar --demo | Exit 0; concurrency and ledger demo completed |

The service tests added for 2.0.6 cover scheduled one-time execution, restart/duplicate protection, recurring pause/resume/cancel and failed-run history, beneficiary favorites/activation/daily limits, and rollback after injected bill-persistence failure. The browser test visits the schedule page but does not submit a schedule.

## JaCoCo clean unit run

| Metric | Coverage |
|---|---:|
| Instructions | 50.95% |
| Branches | 41.14% |
| Lines | 56.48% |
| Methods | 60.93% |
| Classes | 88.43% |

Configured coverage thresholds were not met. These are code-coverage figures, not a feature-completion measure. The browser and JavaFX profiles repeat the unit suite and test one representative UI path each. Shade emitted metadata/module-info warnings; the JAR built and launched. No vulnerability scan or penetration test was performed.
