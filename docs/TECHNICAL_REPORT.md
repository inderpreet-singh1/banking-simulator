# Technical Report: Concurrent Banking Simulator 2.0.6

The shared console, browser and JavaFX architecture remains. Version 2.0.6 adds persisted one-time/recurring beneficiary transfers and beneficiary controls. A local worker runs due schedules through BankingService. Successful transfer, ledger, run-history and schedule state updates share a transaction; stable idempotency keys prevent replay. Schedule management UI currently exists in the browser only.

Bill, card, loan, insurance, forex and mutual-fund product records now commit with their corresponding account movement in the modified paths. The clean unit run passed 70 tests; browser and JavaFX profiles passed one representative test each. JaCoCo coverage is 56.48% line and 41.14% branch.

H2, BigDecimal money paths, transaction services and the existing interfaces are retained. This remains a single-process educational simulator. Full master-prompt acceptance is NO-GO. See the verification matrix, limitations and security audit.
