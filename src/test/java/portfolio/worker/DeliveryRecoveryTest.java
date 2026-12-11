package portfolio.worker;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * M2/M3 recovery paths of the scheduled delivery worker, against an in-process stateful ledger
 * that follows the shared contract. The real-Rails SIGKILL drills remain in integration/verify.py;
 * here the "crash" is an aborted local transaction and the replacement is the next scheduled claim.
 */
@Testcontainers
@ActiveProfiles("delivery")
@org.springframework.test.annotation.DirtiesContext // stop the scheduler before this class's container goes away
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class DeliveryRecoveryTest {
    @Container @ServiceConnection
    static PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:16");

    static final ObjectMapper JSON = new ObjectMapper();
    static final FakeLedger ledger = FakeLedger.start();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("ledger.url", () -> ledger.url());
        r.add("ledger.poll-ms", () -> "100");
    }

    @AfterAll static void stop() { ledger.server.stop(0); }

    @Autowired JdbcTemplate sql;

    @Test
    void lostResponseAfterCommitResolvesByDigestLookup() throws Exception {
        UUID op = UUID.randomUUID();
        ledger.dropFirstPostResponse.add(op.toString());
        UUID job = enqueue(op);

        await().atMost(Duration.ofSeconds(20)).until(() -> "unknown".equals(state(job).get("state")));
        var before = state(job);
        assertEquals(1L, before.get("fence"));
        assertNull(before.get("result"));
        assertEquals(1, ledger.committed(op), "Rails-equivalent commit happened before the reply was lost");

        await().atMost(Duration.ofSeconds(30)).until(() -> "done".equals(state(job).get("state")));
        var after = state(job);
        assertEquals(2L, after.get("fence"));
        assertEquals(2, after.get("attempts"));
        assertEquals(List.of("POST", "GET"), ledger.calls(op), "one POST, then lookup; no duplicate POST");
        assertEquals(ledger.receipt(op).get("request_digest").asText(),
            JSON.readTree(after.get("result").toString()).get("request_digest").asText());
    }

    @Test
    void crashBeforeLocalDoneCommitResolvesByDigestLookup() throws Exception {
        UUID op = UUID.randomUUID();
        // Abort the first local 'done' commit for this job, as if the JVM died after receiving 201.
        sql.execute("CREATE SEQUENCE IF NOT EXISTS abort_once_" + op.toString().replace('-', '_'));
        sql.execute("""
            CREATE OR REPLACE FUNCTION abort_first_done() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
              IF NEW.state='done' AND NEW.operation_id='%s'::uuid AND nextval('abort_once_%s')=1 THEN
                RAISE EXCEPTION 'simulated crash before local commit';
              END IF;
              RETURN NEW;
            END $$""".formatted(op, op.toString().replace('-', '_')));
        sql.execute("DROP TRIGGER IF EXISTS abort_first_done ON jobs");
        sql.execute("CREATE TRIGGER abort_first_done BEFORE UPDATE ON jobs FOR EACH ROW EXECUTE FUNCTION abort_first_done()");
        UUID job = enqueue(op);

        await().atMost(Duration.ofSeconds(20)).until(() -> ledger.committed(op) == 1);
        await().atMost(Duration.ofSeconds(5)).until(() -> sql.queryForObject(
            "SELECT last_value FROM abort_once_" + op.toString().replace('-', '_'), Long.class) == 1L);
        var before = state(job);
        assertEquals("submitted", before.get("state"), "local completion rolled back");
        assertEquals(1L, before.get("fence"));
        assertNull(before.get("result"));

        await().atMost(Duration.ofSeconds(40)).until(() -> "done".equals(state(job).get("state")));
        var after = state(job);
        assertEquals(2L, after.get("fence"));
        assertEquals(List.of("POST", "GET"), ledger.calls(op), "replacement looked up instead of re-posting");
        sql.execute("DROP TRIGGER abort_first_done ON jobs");
    }

    private UUID enqueue(UUID op) throws Exception {
        JsonNode vectors = JSON.readTree(new File("contract/fixtures/operations.json")).get("vectors");
        ObjectNode payload = ((ObjectNode) vectors.get(0).get("request").deepCopy()).put("operation_id", op.toString());
        return sql.queryForObject("INSERT INTO jobs(id,operation_id,payload) VALUES (gen_random_uuid(),?,?::jsonb) RETURNING id",
            UUID.class, op, payload.toString());
    }

    private Map<String, Object> state(UUID job) {
        return sql.queryForMap("SELECT state, fence, attempts, result::text AS result FROM jobs WHERE id=?", job);
    }

    /** Stateful contract ledger. A dropped response is committed first, then the connection is closed with no reply. */
    static final class FakeLedger {
        final HttpServer server;
        final Set<String> dropFirstPostResponse = ConcurrentHashMap.newKeySet();
        final Map<String, JsonNode> posted = new ConcurrentHashMap<>();
        final Map<String, List<String>> calls = new ConcurrentHashMap<>();
        /** Ledger-side effects (postings) per operation ID. */
        final Map<String, Integer> effects = new ConcurrentHashMap<>();
        /** Counterexample mode: every POST creates a new posting, ignoring the operation ID. */
        volatile boolean nonIdempotent = false;

        private FakeLedger(HttpServer server) { this.server = server; }

        static FakeLedger start() {
            try {
                var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                var ledger = new FakeLedger(server);
                server.createContext("/api/operations", ledger::handle);
                server.setExecutor(Executors.newCachedThreadPool());
                server.start();
                return ledger;
            } catch (Exception e) { throw new IllegalStateException(e); }
        }

        String url() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/operations"; }
        int committed(UUID op) { return posted.containsKey(op.toString()) ? 1 : 0; }
        JsonNode receipt(UUID op) { return posted.get(op.toString()); }
        List<String> calls(UUID op) { return List.copyOf(calls.getOrDefault(op.toString(), List.of())); }

        private synchronized void handle(HttpExchange ex) throws java.io.IOException {
            if (ex.getRequestMethod().equals("GET")) {
                String id = ex.getRequestURI().getPath().replaceFirst(".*/", "");
                calls.computeIfAbsent(id, k -> new CopyOnWriteArrayList<>()).add("GET");
                JsonNode r = posted.get(id);
                reply(ex, r == null ? 404 : 200, r == null ? JSON.createObjectNode().put("error", "operation_not_found") : r);
                return;
            }
            JsonNode body = JSON.readTree(ex.getRequestBody());
            String id = body.path("operation_id").asText();
            calls.computeIfAbsent(id, k -> new CopyOnWriteArrayList<>()).add("POST");
            String digest;
            try { digest = PostingDigest.digest(body, JSON); }
            catch (Exception e) { reply(ex, 422, JSON.createObjectNode().put("error", "invalid_operation")); return; }
            JsonNode prior = nonIdempotent ? null : posted.get(id);
            if (prior != null) {
                if (prior.get("request_digest").asText().equals(digest)) reply(ex, 200, prior);
                else reply(ex, 409, JSON.createObjectNode().put("error", "operation_id_conflict"));
                return;
            }
            ObjectNode r = JSON.createObjectNode().put("operation_id", id).put("status", "posted")
                .put("request_digest", digest).put("ledger_seq", posted.size() + 1L);
            posted.put(id, r);
            effects.merge(id, 1, Integer::sum);
            if (dropFirstPostResponse.remove(id)) {
                // Committed; now lose the reply. An uncaught handler exception makes HttpServer close the connection.
                throw new java.io.IOException("drop response after commit");
            }
            reply(ex, 201, r);
        }

        private static void reply(HttpExchange ex, int status, JsonNode body) throws java.io.IOException {
            byte[] bytes = JSON.writeValueAsBytes(body);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, bytes.length);
            try (var out = ex.getResponseBody()) { out.write(bytes); }
        }
    }
}
