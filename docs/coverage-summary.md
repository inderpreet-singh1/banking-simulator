# Test Coverage Summary

Captured JaCoCo report from `.\mvnw.cmd '-Pbrowser-e2e,desktop-e2e' verify` on 2026-11-07 using JDK 17.0.21. The run includes 52 regular tests (including the live HTTP smoke test), the real Chrome browser flow, and the JavaFX interaction test; all 54 tests passed without skips.

| Package | Instruction coverage | Branch coverage |
| --- | ---: | ---: |
| Whole application | 68.64% | 55.56% |
| `model` | 92.72% | 70.00% |
| `service` | 85.41% | 63.13% |
| `dao` | 93.04% | 78.99% |
| `db` | 72.14% | 56.58% |
| Console/web entry points | 61.83% | 43.83% |
| JavaFX desktop UI | 43.22% | 31.31% |
| Exceptions | 100.00% | n/a |

The HTML report is available at [coverage-report/index.html](coverage-report/index.html). These figures measure executed bytecode; they are not a production-readiness guarantee. The integration flows cover browser and JavaFX registration, sign-in, account creation, deposit confirmation/cancellation, profile editing, and JavaFX XLSX statement export. Broader manual visual checks remain in [ui-smoke-checklist.md](ui-smoke-checklist.md).
