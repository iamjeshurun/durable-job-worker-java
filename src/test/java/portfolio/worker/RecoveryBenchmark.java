package portfolio.worker;

import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * M4 timed run (only with -Dm4=true): JOBS jobs enqueued at once, each job's first response dropped
 * after commit with probability P (java.util.Random(SEED)), against the idempotent contract ledger.
 * Measures time from enqueue to done (database clock), throughput, ledger calls per job and
 * duplicate effects; writes reports/recovery-<policy>.json. scripts/recovery_report.py merges them.
 */
final class RecoveryBenchmark {
    static void run(String policy, JdbcTemplate sql, DeliveryRecoveryTest.FakeLedger ledger) throws Exception {
        long seed = Long.getLong("seed", 42L);
        int jobs = Integer.getInteger("jobs", 200);
        double p = Double.parseDouble(System.getProperty("dropRate", "0.2"));
        Random rng = new Random(seed);
        JsonNode vector = new ObjectMapper().readTree(new File("contract/fixtures/operations.json")).get("vectors").get(0);
        List<UUID> ops = new ArrayList<>();
        int dropped = 0;
        for (int i = 0; i < jobs; i++) {
            UUID op = UUID.randomUUID();
            ops.add(op);
            if (rng.nextDouble() < p) { ledger.dropFirstPostResponse.add(op.toString()); dropped++; }
        }
        for (UUID op : ops) {
            ObjectNode payload = ((ObjectNode) vector.get("request").deepCopy()).put("operation_id", op.toString());
            sql.update("INSERT INTO jobs(id,operation_id,payload,updated_at) VALUES (gen_random_uuid(),?,?::jsonb,clock_timestamp())", op, payload.toString());
        }
        sql.execute("CREATE TABLE IF NOT EXISTS bench_enqueued AS SELECT operation_id, updated_at AS enqueued_at FROM jobs WHERE false");
        sql.update("INSERT INTO bench_enqueued SELECT operation_id, updated_at FROM jobs WHERE operation_id = ANY(?::uuid[])",
                   (Object) ops.stream().map(UUID::toString).toArray(String[]::new));
        long t0 = System.nanoTime();
        await().atMost(Duration.ofMinutes(10)).pollInterval(Duration.ofMillis(200)).until(() -> sql.queryForObject(
            "SELECT count(*) FROM jobs WHERE operation_id = ANY(?::uuid[]) AND state IN ('done','conflict','failed')",
            Integer.class, (Object) ops.stream().map(UUID::toString).toArray(String[]::new)) == jobs);
        double wall = (System.nanoTime() - t0) / 1e9;
        List<Double> delays = sql.queryForList(
            "SELECT extract(epoch FROM j.updated_at - b.enqueued_at)::float8 FROM jobs j JOIN bench_enqueued b USING (operation_id) " +
            "WHERE j.operation_id = ANY(?::uuid[]) ORDER BY 1", Double.class, (Object) ops.stream().map(UUID::toString).toArray(String[]::new));
        int posts = 0, gets = 0, dup = 0;
        for (UUID op : ops) {
            for (String c : ledger.calls(op)) { if (c.equals("POST")) posts++; else gets++; }
            dup += Math.max(0, ledger.effects.getOrDefault(op.toString(), 0) - 1);
        }
        int notDone = sql.queryForObject("SELECT count(*) FROM jobs WHERE operation_id = ANY(?::uuid[]) AND state <> 'done'",
                                         Integer.class, (Object) ops.stream().map(UUID::toString).toArray(String[]::new));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("policy", policy); out.put("seed", seed); out.put("jobs", jobs); out.put("dropped", dropped);
        out.put("duplicate_effects", dup); out.put("not_done", notDone); out.put("posts", posts); out.put("gets", gets);
        out.put("wall_seconds", wall); out.put("throughput_jobs_per_s", jobs / wall);
        out.put("delay_p50_s", delays.get(delays.size() / 2)); out.put("delay_p95_s", delays.get((int) Math.ceil(delays.size() * 0.95) - 1));
        out.put("delay_max_s", delays.get(delays.size() - 1));
        Files.createDirectories(Path.of("reports"));
        Files.writeString(Path.of("reports/recovery-" + policy + ".json"), new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(out));
    }
}
