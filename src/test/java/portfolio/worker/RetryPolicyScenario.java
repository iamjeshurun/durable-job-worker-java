package portfolio.worker;

import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.time.Duration;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Seeded M4 scenario: K jobs, each of whose first POST response is dropped after commit with
 * probability p (java.util.Random(seed)). Runs against the in-process contract ledger in either its
 * idempotent mode or the non-idempotent counterexample mode, and reports effects and calls.
 */
final class RetryPolicyScenario {
    record Outcome(int jobs, int dropped, int duplicateEffects, int unresolved, int posts, int gets) {}

    static Outcome run(JdbcTemplate sql, DeliveryRecoveryTest.FakeLedger ledger, boolean nonIdempotent,
                       long seed, int jobs, double p) throws Exception {
        ledger.nonIdempotent = nonIdempotent;
        Random rng = new Random(seed);
        JsonNode vector = new ObjectMapper().readTree(new File("contract/fixtures/operations.json")).get("vectors").get(0);
        List<UUID> ops = new ArrayList<>();
        int dropped = 0;
        for (int i = 0; i < jobs; i++) {
            UUID op = UUID.randomUUID();
            ops.add(op);
            if (rng.nextDouble() < p) {
                ledger.dropFirstPostResponse.add(op.toString());
                dropped++;
            }
            ObjectNode payload = ((ObjectNode) vector.get("request").deepCopy()).put("operation_id", op.toString());
            sql.update("INSERT INTO jobs(id,operation_id,payload) VALUES (gen_random_uuid(),?,?::jsonb)", op, payload.toString());
        }
        await().atMost(Duration.ofSeconds(90)).until(() -> sql.queryForObject(
            "SELECT count(*) FROM jobs WHERE operation_id = ANY(?::uuid[]) AND state NOT IN ('queued','submitted','unknown')",
            Integer.class, (Object) ops.stream().map(UUID::toString).toArray(String[]::new)) == jobs);
        int duplicates = 0, unresolved = 0, posts = 0, gets = 0;
        for (UUID op : ops) {
            duplicates += Math.max(0, ledger.effects.getOrDefault(op.toString(), 0) - 1);
            for (String c : ledger.calls(op)) { if (c.equals("POST")) posts++; else gets++; }
            String state = sql.queryForObject("SELECT state FROM jobs WHERE operation_id=?", String.class, op);
            if (!state.equals("done")) unresolved++;
        }
        ledger.nonIdempotent = false;
        return new Outcome(jobs, dropped, duplicates, unresolved, posts, gets);
    }
}
