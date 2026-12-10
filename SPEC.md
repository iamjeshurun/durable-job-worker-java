# Durable job worker (Java, new) — target résumés: SWE (lead), Finance, Cloud

## One-line pitch
A Java worker service that posts settlement jobs to the ledger exactly once in effect, through crashes, expired leases and lost responses.

## Stack (fixed, no substitutions)
Java 21, Spring Boot 3, PostgreSQL 16 (its own schema), JUnit 5, Testcontainers, WireMock, Micrometer.

## Data model
`jobs(id, operation_id uuid UNIQUE, payload jsonb, state, lease_owner, lease_expires_at, fence bigint, attempts, result jsonb, updated_at)`
- `operation_id` is generated once, at enqueue, and never changes.
- `state`: queued → leased → submitted → done | unknown | failed
- Claim with `SELECT … FOR UPDATE SKIP LOCKED`; each claim increments `fence`.

## Interfaces
- Ledger: the [shared ledger contract](contract/CONTRACT.md) and its versioned JSON fixtures (`POST /api/operations`, `GET /api/operations/:id`).
- Fixture ledger (WireMock) with modes: `ok`, `drop-after-commit`, `500`, `slow`, `non-idempotent` (for showing what blind retry breaks).
- Own API: `POST /jobs`, `GET /jobs/:id`, `/actuator/prometheus`.

## Milestones
- **M1: concurrent workers with leases.** Four workers process 1,000 jobs; each job reaches `done` once, and only the current fence holder can mutate the job. Pause A across lease expiry, let B reclaim, then resume A; assert zero rows updated by A and a single external posting.
  Done when: `make m1` passes.
- **M2: crash between commit and ack.** A test hook kills a worker (SIGKILL) after Rails returns success but before local done commits. After restart, exactly one committed local result exists.
  Done when: `make m2` passes.
- **M3: lost response.** Against `drop-after-commit`, the worker marks the job `unknown`, looks it up by operation ID and verifies request_digest before done. On mismatch enter terminal conflict. On 404 stay unresolved and retry within budget using the identical ID and payload; preserve unknown on exhaustion. The same scenario passes against the real Rails ledger.
  Done when: `make m3` and `make m3-integration` (Docker Compose with the Rails ledger) pass.
- **M4 (L3): recovery strategies under seeded failures.** Seeded schedule of crashes, expired leases, a stale worker waking after its lease expired, and dropped responses. Compare blind retry against stable-ID lookup plus reconciliation, and fencing tokens against none. Use the same real idempotent ledger for both retry policies and compare extra calls and time to resolution. Use the non-idempotent fixture solely as a separate counterexample. Report duplicate effects, unresolved outcomes, throughput and p95 queue delay.
  Done when: `make m4 SEED=42` writes `reports/recovery.md`.

## Out of scope
Kafka, distributed transactions, a UI. Formal modeling (TLA+) only if one concrete interleaving stays hard to reason about after M4.

## Interview story
- **Decision:** a caller-generated stable operation ID, with lookup when the outcome is unknown.
- **Alternative rejected:** blind retry (at-least-once).
- **Failure that changed my mind:** against the non-idempotent fixture, blind retry posts twice.
- **Where it breaks:** a stale worker after lease expiry; fencing tokens are the fix, and M4 shows what happens without them.
