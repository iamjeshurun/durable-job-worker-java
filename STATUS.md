# Day 2 · Durable job worker

Verified December 10, 2026 on Java 21, Spring Boot 3 and PostgreSQL 16 in Docker. The in-memory fixture ledger implements the shared HTTP contract under the fixture Spring profile. Three digest vectors and eight HTTP scenarios passed. An expired owner was refused completion after reclaim, the current owner completed once, and repeat completion was rejected. Four concurrent HTTP worker clients drained 1,000 unique database jobs with one successful completion per job.

Run make up and wait for startup, then make contract-test against the fresh fixture ledger and make m1 against a queue with no pending jobs. Restarting the app resets the in-memory ledger. The job queue lives in PostgreSQL. The current test clients drive claim and completion; real Rails submission, durable unknown-state reconciliation and process-kill recovery belong to the next milestone.

## Day 3 · Real-service restart drills

- drop: job df66ec72-d3a9-4777-9e10-5e14b23ea2ed, operation 869fae0d-80ca-4da1-99f1-d77e6878e686. Before restart: unknown, fence 1. After restart: done, fence 2. One Rails POST, one GET, one sealed ledger posting with two balancing entries.
- kill-before-local-commit: job a1f6a41f-e2ab-474c-a88e-c6e14302dfac, operation daa27013-9d80-41ec-9427-4ef86d60fe70. Before restart: submitted, fence 1. After restart: done, fence 2. One Rails POST, one GET, one sealed ledger posting with two balancing entries.

Both replacement workers recomputed the request digest from the persisted payload and accepted the original Rails receipt. The failure proxy logged the first committed 201 before dropping the reply. The second drill killed Java during its explicit local completion transaction. No duplicate POST occurred in either trace. These are two synthetic settlement scenarios against the real Rails API and separate PostgreSQL databases in a single test stack.

[Recorded HTTP and database evidence](reports/day3-recovery.json) · [Reproduction instructions](integration/README.md)

## Day 4 · Integration harness follows the Rails migrations

ledger-rails is now a conventional Rails 8 app that applies its schema by migration at startup (ledger-rails PR 2). integration/compose.yaml no longer mounts the removed db/schema.sql. `make m3-integration` passed on December 10, 2026 against ledger-rails e36b2b5. Both drills ended done at fence 2, with one operation and two entries in the ledger. Evidence is in [reports/day4-rails-app-recovery.json](reports/day4-rails-app-recovery.json); the Day 3 report is unchanged.
