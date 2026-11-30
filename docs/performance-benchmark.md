# Performance and Concurrency Demonstration — 2.0.6

The packaged executable JAR was run on 2026-11-22 with embedded H2 and eight worker threads. It completed 210 mixed concurrent transactions in 0.470 seconds (446.84 transactions/second wall-clock) in this run. All 210 operations succeeded. Total account funds changed from 20000.00 to 20960.00, matching deposits less withdrawals.

The overdraft race submitted 30 withdrawals of 10.00 against 100.00: 10 succeeded, 20 were rejected, and the final balance was zero. Ledger reconciliation matched 21690.00 in debits and credits. The full output, including sample balance transitions, is in concurrent-demo-output.txt.

This is a correctness/concurrency demonstration, not a controlled benchmark or production capacity estimate. No production-like load, long-duration or multi-node test was run.
