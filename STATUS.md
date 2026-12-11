# Day 2 · Durable job worker

Verified December 10, 2026 on Java 21, Spring Boot 3 and PostgreSQL 16 in Docker. The in-memory fixture ledger implements the shared HTTP contract under the fixture Spring profile. Three digest vectors and eight HTTP scenarios passed. An expired owner was refused completion after reclaim, the current owner completed once, and repeat completion was rejected. Four concurrent HTTP worker clients drained 1,000 unique database jobs with one successful completion per job.

Run make up and wait for startup, then make contract-test against the fresh fixture ledger and make m1 against a queue with no pending jobs. Restarting the app resets the in-memory ledger. The job queue lives in PostgreSQL. The current test clients drive claim and completion; real Rails submission, durable unknown-state reconciliation and process-kill recovery belong to the next milestone.

## Day 3 · Real-service restart drills

- drop: job df66ec72-d3a9-4777-9e10-5e14b23ea2ed, operation 869fae0d-80ca-4da1-99f1-d77e6878e686. Before restart: unknown, fence 1. After restart: done, fence 2. One Rails POST, one GET, one sealed ledger posting with two balancing entries.
- kill-before-local-commit: job a1f6a41f-e2ab-474c-a88e-c6e14302dfac, operation daa27013-9d80-41ec-9427-4ef86d60fe70. Before restart: submitted, fence 1. After restart: done, fence 2. One Rails POST, one GET, one sealed ledger posting with two balancing entries.

Both replacement workers recomputed the request digest from the persisted payload and accepted the original Rails receipt. The failure proxy logged the first committed 201 before dropping the reply. The second drill killed Java during its explicit local completion transaction. No duplicate POST occurred in either trace. These are two synthetic settlement scenarios against the real Rails API and separate PostgreSQL databases in a single test stack.

[Recorded HTTP and database evidence](reports/day3-recovery.json) · [Reproduction instructions](integration/README.md)

## Day 4 · JUnit 5 + Testcontainers suite

`make test` runs 5 JUnit tests against PostgreSQL 16 in Testcontainers. It uses host Maven when present; otherwise it runs Maven in the maven:3.9-eclipse-temurin-21 image with the Docker socket mounted. Verified December 10, 2026: `Tests run: 5, Failures: 0, Errors: 0, Skipped: 0`, BUILD SUCCESS, on two consecutive runs.

- PostingDigestTest: the three shared digest vectors.
- LeaseFencingTest: the expired owner gets 409 and leaves the row unchanged. The current owner completes once and a repeat gets 409. Four concurrent clients complete 1,000 unique jobs, each done at fence 1 after one attempt.
- DeliveryRecoveryTest (delivery profile, in-process contract ledger): (1) the reply is lost after commit, the job becomes unknown at fence 1, and then GET → digest match → done at fence 2. (2) The first local done update is aborted after a 201, the job stays submitted at fence 1, and then GET → done at fence 2. Both record exactly one POST and one GET.

These tests simulate the crash with an aborted transaction and the next scheduled claim. The real SIGKILL drills against Rails remain `make m3-integration` and were not rerun here. The existing Python checks still pass against a freshly rebuilt image: `make contract-test` (3 digest vectors, 8 HTTP steps) and `make m1`. The Dockerfile now packages with -DskipTests. Next: CI.

## Day 4 · Integration harness follows the Rails migrations

ledger-rails is now a conventional Rails 8 app that applies its schema by migration at startup (ledger-rails PR 2). integration/compose.yaml no longer mounts the removed db/schema.sql. `make m3-integration` passed on December 10, 2026 against ledger-rails e36b2b5. Both drills ended done at fence 2, with one operation and two entries in the ledger. Evidence is in [reports/day4-rails-app-recovery.json](reports/day4-rails-app-recovery.json); the Day 3 report is unchanged.

## Day 4 · CI

GitHub Actions (.github/workflows/ci.yml) has two jobs: **test** (`make test`) and **contract** (the existing Python checks against the Compose stack). First run on PR 3, December 10, 2026: both jobs passed (test 1m21s with Testcontainers PostgreSQL; contract 1m15s).

## M4 · recovery strategies: seeded scenarios (timed comparison held)

`ledger.retry-policy=lookup|blind`. The default, lookup, is unchanged: after an unknown outcome the next claim looks up the operation ID first. `blind` re-POSTs; it exists only for this comparison. The in-process contract ledger gained a non-idempotent counterexample mode and counts ledger-side effects per operation ID. RetryPolicyScenario uses java.util.Random(42) to choose which jobs' first responses are dropped after commit (6 of 12).

| policy | ledger | dropped | duplicate effects | unresolved | POSTs | GETs |
|---|---|---:|---:|---:|---:|---:|
| lookup | idempotent | 6 | 0 | 0 | 12 | 6 |
| lookup | non-idempotent | 6 | 0 | 0 | 12 | 6 |
| blind | idempotent | 6 | 0 | 0 | 18 | 0 |
| blind | non-idempotent | 6 | **6** | 0 | 18 | 0 |

RetryPolicyLookupTest and RetryPolicyBlindTest assert these counts. Blind retry is safe only because the real ledger is idempotent; against the counterexample, every lost response posts twice. Lookup costs one GET per lost response and no extra POSTs.

Test status (December 11, 2026, run while the canary benchmark loaded the Mac): the new M4 tests and the others passed, but `crashBeforeLocalDoneCommitResolvesByDigestLookup` failed once (fence 3, expected 2). It passed when rerun on its own. This looks timing-related under CPU load (an extra lease expiry); a full `make test` rerun is due once the Mac is idle. **Held:** fencing on/off, expired leases and stale workers in the seeded schedule, and the timed throughput and p95 queue-delay comparison (`make m4 SEED=42`).

## M4 · timed retry-policy comparison: done for dropped responses (December 11, 2026)

`make m4 SEED=42` → reports/recovery.md (and recovery-lookup.json, recovery-blind.json). 200 jobs are enqueued at once, and 31 of them, chosen by java.util.Random(42) at a 20% rate, have their first response dropped after commit. The ledger is the idempotent in-process contract ledger; one delivery worker drains the queue. Queue delay is the database-clock time from enqueue to done.

| policy | duplicate effects | not done | POSTs | GETs | throughput jobs/s | delay p50 s | p95 s | max s |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| lookup | 0 | 0 | 200 | 31 | 11.0 | 8.31 | 15.17 | 18.18 |
| blind | 0 | 0 | 231 | 0 | 10.3 | 8.78 | 15.65 | 19.34 |

Against the idempotent ledger, both policies end with one effect per job. Blind retry costs one extra POST per lost response; lookup costs one GET. Throughput and delay are close, because both wait the same 5 s unknown-state lease before retrying. The safety difference shows only against a non-idempotent ledger (RetryPolicyBlindTest: 6 duplicate effects for 6 lost responses). `make test`: 9 run, 2 skipped (the timed classes, which need -Dm4=true), 0 failures.

Not covered yet: fencing on/off with a stale worker in the timed schedule, crash schedules, more than one worker, and repeated runs for variance. The host load was 6–8, so the timings are illustrative.
