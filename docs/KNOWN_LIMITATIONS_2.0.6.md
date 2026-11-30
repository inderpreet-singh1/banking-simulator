# Known Limitations — Banking Simulator 2.0.6

- Educational simulator with embedded H2; no real bank, payment, card, biller, lending, insurance or market provider integrations.
- Scheduled-transfer management UI is browser-only. The local worker processes while the application runs; JavaFX/console have no equivalent pages. Browser E2E renders this page but does not create a schedule.
- Scheduled billers are not supported. Scheduling is a single-process app worker, not a separately operated service.
- RD automation, installment history/retry and maturity alerts are incomplete.
- Login history/session controls and notification preferences are partial; sessions are in-memory and process-local.
- Credit card statements/reminders, loan early payoff, insurance renewals/cancellation and portions of admin workflows remain incomplete.
- JavaFX and console do not mirror every web module.
- Clean unit coverage is 56.48% line and 41.14% branch; configured coverage thresholds were not met.
- UI automation covers representative workflows only. Console account-opening E2E is not automated.
- No dependency CVE scan, external penetration test, production-like load test or multi-node test was run.
- Demo credentials and HTTP without configured TLS are for isolated local demonstrations.
- Do not use this simulator to hold real customer data or funds.
