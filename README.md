# durable-job-worker-java

A Java 21 / Spring Boot 3 job worker that posts settlement jobs to the [Rails ledger](https://github.com/iamjeshurun/ledger-rails) exactly once in effect, through worker crashes, expired leases and lost responses. Jobs live in PostgreSQL and are claimed with `SELECT … FOR UPDATE SKIP LOCKED`. Every claim increments a fence, so only the current lease holder can complete a job.

## The decision

**Each job gets a stable operation ID at enqueue. When the outcome of a POST is unknown, the worker looks the operation up by that ID instead of retrying blindly.** It accepts the ledger's receipt only if the request digest matches its own persisted payload; a mismatch is a terminal conflict.

- **Rejected alternative:** blind retry (at-least-once delivery).
- **Why:** blind retry is only safe if the downstream service is idempotent. Against a non-idempotent ledger, every lost response posts twice (table below).
- **Cost:** one GET per lost response.

## Results

**Recovery drills against the real Rails ledger** (December 10, 2026; [trace](reports/day3-recovery.json), [how the drill works](integration/README.md)):

- *Response lost after commit:* a fault proxy dropped Rails' 201. The job was left `unknown`. After SIGKILL and restart the new worker took the job at fence 2, looked it up, matched the digest and marked it done. One POST, one GET, one ledger operation with two balancing entries.
- *Killed before local commit:* Java was SIGKILLed inside its completion transaction. Same outcome, no duplicate POST.

**Retry policy comparison** (seeded with `Random(42)`, 12 jobs, 6 responses dropped after commit; asserted by JUnit tests):

| policy | ledger | duplicate effects | POSTs | GETs |
|---|---|---:|---:|---:|
| lookup | idempotent | 0 | 12 | 6 |
| lookup | non-idempotent | 0 | 12 | 6 |
| blind | idempotent | 0 | 18 | 0 |
| blind | non-idempotent | **6** | 18 | 0 |

**Leases and fencing:** an expired owner is refused completion after another worker reclaims the job. Four concurrent clients drained 1,000 jobs with exactly one completion each.

Full log of what was verified, and how: [STATUS.md](STATUS.md). Milestones: [SPEC.md](SPEC.md).

## Run it

Needs Docker and Python 3. Java and Maven are optional; `make test` runs Maven in Docker when they are missing.

```bash
make test             # JUnit 5 + Testcontainers PostgreSQL
make up               # worker (port 18303) + PostgreSQL, with the in-memory fixture ledger
make contract-test    # shared ledger contract checks
make m1               # 4 concurrent clients, 1,000 jobs, lease fencing
make m3-integration   # SIGKILL recovery drills against real Rails
```

`make m3-integration` needs `ledger-rails` checked out next to this repository. It builds an isolated stack and removes it on exit.

## Not done yet

- **M4 timed comparison:** fencing on vs off, stale workers in the seeded schedule, throughput and p95 queue delay (`make m4 SEED=42`) have not been run.
- One drill test (`crashBeforeLocalDoneCommitResolvesByDigestLookup`) failed once while the machine was under heavy load and passed on rerun. A full rerun on an idle machine is pending.
