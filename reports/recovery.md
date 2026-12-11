# M4: recovery policies under dropped responses (seed 42, 200 jobs, drop rate 20%)

Idempotent in-process contract ledger. All jobs are enqueued at once and drained by one delivery worker.
Queue delay = done time minus enqueue time (database clock).

| policy | dropped | duplicate effects | not done | POSTs | GETs | throughput jobs/s | delay p50 s | delay p95 s | max s |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| lookup | 31 | 0 | 0 | 200 | 31 | 11.0 | 8.31 | 15.17 | 18.18 |
| blind | 31 | 0 | 0 | 231 | 0 | 10.3 | 8.78 | 15.65 | 19.34 |

Not covered here: fencing on/off with stale workers (exercised functionally in LeaseFencingTest), crash schedules,
and the non-idempotent counterexample (RetryPolicyBlindTest). Timings are from one loaded Mac and are illustrative.
