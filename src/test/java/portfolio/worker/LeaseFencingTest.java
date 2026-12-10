package portfolio.worker;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** M1: leases and fencing through the job API (no delivery profile, so no scheduled worker runs). */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LeaseFencingTest {
    @Container @ServiceConnection
    static PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:16");

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate sql;

    private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {};

    private ResponseEntity<Map<String, Object>> call(String path, Object body) {
        return http.exchange("/jobs" + path, body == null ? HttpMethod.GET : HttpMethod.POST,
            body == null ? null : new HttpEntity<>(body), MAP);
    }

    private String enqueue(Object payload) {
        var res = call("", Map.of("operationId", UUID.randomUUID().toString(), "payload", payload));
        assertEquals(200, res.getStatusCode().value());
        return res.getBody().get("id").toString();
    }

    private Map<String, Object> claim(String owner, int leaseMillis) {
        return call("/claim", Map.of("owner", owner, "leaseMillis", leaseMillis)).getBody();
    }

    private int complete(Map<String, Object> job, String owner) {
        return call("/" + job.get("id") + "/complete",
            Map.of("owner", owner, "fence", job.get("fence"), "result", Map.of("by", owner))).getStatusCode().value();
    }

    @Test
    void staleFenceHolderGets409AndChangesNothing() throws Exception {
        String id = enqueue(Map.of("index", -1));
        var a = claim("A", 100);
        assertEquals(id, a.get("id"));
        Thread.sleep(150);
        var b = claim("B", 30_000);
        assertEquals(id, b.get("id"));
        assertEquals(((Number) a.get("fence")).longValue() + 1, ((Number) b.get("fence")).longValue());

        assertEquals(409, complete(a, "A"));
        var afterStale = sql.queryForMap("SELECT state, lease_owner, result FROM jobs WHERE id=?::uuid", id);
        assertEquals("leased", afterStale.get("state"));
        assertEquals("B", afterStale.get("lease_owner"));
        assertNull(afterStale.get("result"));

        assertEquals(200, complete(b, "B"));
        assertEquals(409, complete(b, "B"), "repeat completion is rejected");
        var stored = call("/" + id, null).getBody();
        assertEquals("done", stored.get("state"));
        assertEquals("{\"by\": \"B\"}", stored.get("result"));
    }

    @Test
    void fourConcurrentWorkersCompleteOneThousandJobsExactlyOnce() throws Exception {
        Set<String> expected = ConcurrentHashMap.newKeySet();
        try (var pool = Executors.newFixedThreadPool(8)) {
            var futures = new ArrayList<Future<String>>();
            for (int i = 0; i < 1000; i++) { int n = i; futures.add(pool.submit(() -> enqueue(Map.of("index", n)))); }
            for (var f : futures) expected.add(f.get());
        }
        assertEquals(1000, expected.size());

        List<String> completed = Collections.synchronizedList(new ArrayList<>());
        try (var pool = Executors.newFixedThreadPool(4)) {
            var workers = new ArrayList<Future<?>>();
            for (String owner : List.of("A", "B", "C", "D")) {
                workers.add(pool.submit(() -> {
                    while (true) {
                        var job = claim(owner, 60_000);
                        if (job == null || job.isEmpty()) return null;
                        assertEquals(200, complete(job, owner));
                        completed.add(job.get("id").toString());
                    }
                }));
            }
            for (var w : workers) w.get(2, TimeUnit.MINUTES);
        }
        assertEquals(1000, completed.size());
        assertEquals(expected, new HashSet<>(completed));
        var placeholders = String.join(",", Collections.nCopies(expected.size(), "?::uuid"));
        assertEquals(1000, sql.queryForObject(
            "SELECT count(*) FROM jobs WHERE state='done' AND fence=1 AND attempts=1 AND id IN (" + placeholders + ")",
            Integer.class, expected.toArray()));
    }
}
