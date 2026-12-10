# Day 3 recovery drill

Check out ledger-rails and durable-job-worker-java into sibling directories. From the Java repository run `make m3-integration` with Docker Compose and Python 3. Each run creates an isolated stack and removes its containers and database volumes on exit. The delivery Spring profile enables the scheduled worker and points it at a test-only HTTP proxy forwarding to real Rails. The fixture ledger profile is disabled.

1. The proxy reads a complete 201 from Rails, logs the committed receipt and closes the downstream connection without sending headers or bytes to Java. Capture durable unknown state, kill the JVM with SIGKILL and start it again.
2. Pass the second real 201 through. A test-only database trigger delays the first local completion inside its transaction. Kill Java after PostgreSQL reports that transaction is sleeping, then restart it.

In each case the replacement increments the fence, looks up the original operation ID, compares the returned digest against the canonical persisted payload, and commits done. The harness reads both PostgreSQL instances, checks the raw proxy events and saves the corresponding receipts. The report distinguishes the two independent jobs. For a missing operation the worker can retry the same ID and payload; a conflicting digest is terminal. The captured drills concern successful lookup after an ambiguous commit.

During development the second drill caught an autocommit subtlety: PostgreSQL finished the sleeping completion statement even after Java died. The job was already done on fence 1, so that run could not demonstrate recovery by the replacement. Completion now uses an explicit transaction. Killing the client before it can send COMMIT leaves the submitted job recoverable, and the test requires fence 2 and a GET receipt before accepting the result.
