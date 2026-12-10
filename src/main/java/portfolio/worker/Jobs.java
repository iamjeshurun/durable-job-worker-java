package portfolio.worker;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/jobs")
class Jobs {
    private final JdbcTemplate db;
    Jobs(JdbcTemplate db) { this.db = db; }

    record Submission(UUID operationId, JsonNode payload) {}
    record Claim(String owner, int leaseMillis) {}
    record Completion(String owner, long fence, JsonNode result) {}

    @PostMapping
    Map<String,Object> enqueue(@RequestBody Submission input) {
        if (input.operationId() == null || input.payload() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var rows = db.queryForList("""
            INSERT INTO jobs(id,operation_id,payload) VALUES (?,?,?::jsonb)
            ON CONFLICT(operation_id) DO UPDATE SET operation_id=excluded.operation_id
              WHERE jobs.payload=excluded.payload RETURNING id,operation_id
            """, UUID.randomUUID(), input.operationId(), input.payload().toString());
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return rows.getFirst();
    }

    @GetMapping("/{id}")
    Map<String,Object> lookup(@PathVariable UUID id) {
        return db.queryForList("SELECT id,operation_id,state,lease_owner,fence,attempts,result::text AS result FROM jobs WHERE id=?", id)
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @PostMapping("/claim")
    Map<String,Object> claim(@RequestBody Claim input) {
        if (input.owner() == null || input.owner().isBlank() || input.leaseMillis() < 1 || input.leaseMillis() > 3600000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return db.queryForList("""
            WITH next_job AS (
              SELECT id FROM jobs WHERE state='queued'
                OR (state='leased' AND lease_expires_at<=clock_timestamp())
              ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED
            ) UPDATE jobs j SET state='leased', lease_owner=?, attempts=attempts+1,
              fence=fence+1, lease_expires_at=clock_timestamp()+(? * interval '1 millisecond')
              FROM next_job WHERE j.id=next_job.id
              RETURNING j.id,operation_id,payload::text AS payload,fence,lease_expires_at
            """, input.owner(),input.leaseMillis()).stream().findFirst().orElseGet(Map::of);
    }

    @PostMapping("/{id}/complete")
    Map<String,String> complete(@PathVariable UUID id,@RequestBody Completion input) {
        if (input.result() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        int changed = db.update("""
            UPDATE jobs SET state='done', result=?::jsonb,lease_owner=NULL,lease_expires_at=NULL
            WHERE id=? AND state='leased' AND lease_owner=? AND fence=? AND lease_expires_at>clock_timestamp()
            """, input.result().toString(),id,input.owner(),input.fence());
        if (changed != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, "Lease is stale");
        return Map.of("state","done");
    }
}
