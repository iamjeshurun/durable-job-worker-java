# Settlement posting contract v1

Both implementations consume fixtures/operations.json. This first slice handles USD cents. Rails is authoritative for the ledger. Java owns leases and job outcomes. Use only disposable test ledgers for conformance runs.

## Request identity

POST /api/operations accepts exactly operation_id (canonical lowercase UUID), currency ("USD"), effective_date (valid ISO calendar date), and entries (at least two lines). Each line has account (1–64 ASCII letters, digits, underscore or hyphen), direction (debit or credit), and amount_cents (positive signed-64-bit integer). Reject unknown keys, zero amounts, missing accounts and unequal debit/credit totals with 422 and no writes. Seed CASH and CLEARING fixture accounts. Accept repeated lines and retain their multiplicity.

Canonical digest bytes are UTF-8 for a compact JSON array [currency,effective_date,lines]. Each line is [account,direction,amount_cents]. Sort by ASCII account, ASCII direction and numeric amount. Use decimal integer spelling and no whitespace or trailing newline. Hash with SHA-256, lowercase hex. The operation ID is the lookup key and is excluded from the digest. A line permutation is the same request.

## HTTP outcomes

| Call | Outcome |
|---|---|
| First valid POST | 201 with operation_id, status equal to posted, request_digest and integer ledger_seq |
| Equivalent repeat | 200, identical response fields including original sequence |
| Valid different content under same ID | 409, error equal to operation_id_conflict. Original operation intact |
| GET /api/operations/{uuid} after commit | 200, same posted body |
| GET before visibility or absent | 404, error equal to operation_not_found |
| Invalid posting | 422, error equal to invalid_operation |

Commit the operation, entries and seal together. Enforce uniqueness, balance, nonempty membership, immutable fields and no subsequent entry insertions at the database boundary. Concurrent equivalent requests yield one 201 and one 200. Observe commit order independently of sequence allocation. Effective date selects the business period. A close persists immutable report bytes and membership from one consistent snapshot; later corrections link the original event and appear in a versioned adjustment.

## Recovery contract

A timed-out POST leaves Java in unknown. Lookup 200 plus matching digest permits done. Digest mismatch or POST 409 is terminal conflict. Lookup 404 can race an uncommitted POST. Retry the same persisted payload and ID within the retry budget; exhaustion leaves unknown for reconciliation. Claims increment the fence. Every local transition is conditional on job ID and current fence; zero rows updated means abandon the transition. A fence cannot retract an HTTP call already in flight.

The integration harness must drop the HTTP response after observing a real commit, e.g. with a test-only proxy. Also kill Java after it receives success but before its done commit. Save local states, HTTP trace and ledger evidence. Assert one operation, exactly the original two entries, one local completion, and unchanged report membership. Compare retry policies against the same idempotent service. Keep synthetic fixture, local conformance, real integration, and benchmark results explicitly labeled.
