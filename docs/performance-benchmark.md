# Performance Sample

## Method

Run `java -jar target/banking-simulator-1.0.0-all.jar --demo`. The demo creates an isolated H2 in-memory database, starts an eight-worker executor, and submits 170 real deposit, transfer, and withdrawal operations. It reports wall-clock elapsed time and the corresponding operations per second. Thread-pool startup, H2 initialization outside the timed block, transaction execution, and task completion are represented as shown by the measured region in `ConcurrentDemo`.

This is a repeatable demonstration sample, not a capacity guarantee or statistically controlled benchmark. Results vary with the JVM, CPU, filesystem, and background load. The concurrency tests separately check 1,000 deposits, opposite-direction transfers, multi-service contention, and double-spend prevention.

## Captured run

Environment: Windows project workspace, JDK 17.0.21 runtime and compilation target, embedded H2, eight worker threads. Captured 2026-11-07.

| Measure | Result |
| --- | ---: |
| Successful timed operations | 170 / 170 |
| Wall-clock time | 0.965 s |
| Wall-clock throughput | 176.24 operations/s |
| Ending demo balances | 10,750.00 and 10,210.00 |
| Overdraw race | 10 accepted, 20 rejected, final balance 0.00 |
| Ledger reconciliation | Balanced: 21,490.00 debit and credit |

The complete captured console output is in [`concurrent-demo-output.txt`](concurrent-demo-output.txt). The throughput line is a single observed run and will change when the demo is rerun.
