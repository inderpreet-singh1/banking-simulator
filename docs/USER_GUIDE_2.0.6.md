# User Guide — Banking Simulator 2.0.6

Use Java 17 or newer. From the project folder run:

    java -jar target/banking-simulator-2.0.6-all.jar

The console is the default. Use --web for the local browser interface or --desktop for JavaFX. First account opening requires creating and confirming a numeric 4–6 digit Transaction PIN; the backend stores a salted hash. Later accounts reuse the same PIN.

## Scheduled transfers

In the browser, open Scheduled Transfers. Select a source account and active saved beneficiary, enter amount and optional remarks, choose one-time/daily/weekly/monthly cadence and first payment date, then enter the Transaction PIN. Schedules can be paused/resumed, edited before first payment, or cancelled. The local worker checks due rows while the app runs, and records each run. These are simulated account transfers, not bill payments.

Use Beneficiaries to search, edit, favorite, activate/deactivate, set a daily limit, or delete a recipient. Send Money, deposits, withdrawals and statements remain available through the supported interfaces. Product modules are local simulations and do not contact external providers.

This software is for local educational demonstrations. Read KNOWN_LIMITATIONS_2.0.6.md before use.
