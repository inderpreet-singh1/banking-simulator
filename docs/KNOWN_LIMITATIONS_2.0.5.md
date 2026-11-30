# Known Limitations — 2.0.5

- This is an educational simulator backed by embedded H2. Deposits model outside cash; there are no real bank, payment-network, card-network, insurer, lender, or market integrations.
- Scheduled transfers and automatic recurring-payment execution are not implemented. RD installment actions are simulator workflows, not a background scheduler.
- Beneficiaries can be added, verified, searched, renamed, and deleted; favorite flags are not implemented.
- The active-session and login-history experience is partial. Web sessions are in-memory and local to one process.
- The web UI contains the broadest feature set. JavaFX and console workflows are preserved, but they do not offer every web-only module. Console account opening has no automated end-to-end test in this release.
- Browser end-to-end coverage is one workflow; JavaFX end-to-end coverage is one account-opening workflow. Other module verification is mainly service/database tests.
- JaCoCo coverage is 70.84% of lines and 49.85% of branches for the final unit-test run. This is not proof that every requirement or error path is tested.
- No dependency CVE scan, external penetration test, load test on production-like hardware, or multi-node database test was run.
- Maven Shade reports overlapping dependency metadata/resources and module-info warnings. The shaded artifact launches and the demo completed, but those packaging warnings remain.
- Selenium reported Chrome 157 with the closest available CDP implementation at version 156. The browser workflow passed in this environment.
- The simulator should not be used to hold real customer data or move real money.
