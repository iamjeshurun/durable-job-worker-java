# Day 2 · Durable job worker

Verified December 10, 2026 on Java 21, Spring Boot 3 and PostgreSQL 16 in Docker. The in-memory fixture ledger implements the shared HTTP contract under the fixture Spring profile. Three digest vectors and eight HTTP scenarios passed. An expired owner was refused completion after reclaim, the current owner completed once, and repeat completion was rejected. Four concurrent HTTP worker clients drained 1,000 unique database jobs with one successful completion per job.

Run make up and wait for startup, then make contract-test against the fresh fixture ledger and make m1 against a queue with no pending jobs. Restarting the app resets the in-memory ledger. The job queue lives in PostgreSQL. The current test clients drive claim and completion; real Rails submission, durable unknown-state reconciliation and process-kill recovery belong to the next milestone.

## Day 3

Run `make m3-integration` with both repositories checked out as siblings. [Trace](reports/day3-recovery.json) · [Test environment and recovery logic](integration/README.md)
