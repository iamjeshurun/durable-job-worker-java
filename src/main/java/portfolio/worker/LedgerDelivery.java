package portfolio.worker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.UUID;

@Component
@Profile("delivery")
class LedgerDelivery {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final URI endpoint;
    private final org.springframework.transaction.support.TransactionTemplate transactions;
    private final String owner = UUID.randomUUID().toString();
    /** M4 comparison only: "blind" re-POSTs after an unknown outcome instead of looking it up first. */
    private final boolean blindRetry;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    LedgerDelivery(JdbcTemplate db, ObjectMapper json, org.springframework.transaction.support.TransactionTemplate transactions, @Value("${ledger.url}") URI endpoint,
            @Value("${ledger.retry-policy:lookup}") String retryPolicy) {
        if (!retryPolicy.equals("lookup") && !retryPolicy.equals("blind"))
            throw new IllegalArgumentException("ledger.retry-policy must be lookup or blind");
        this.blindRetry = retryPolicy.equals("blind");
        this.db = db;
        this.json = json;
        this.endpoint = endpoint;
        this.transactions = transactions;
    }

    record Claim(UUID job, UUID operation, String payload, long fence, boolean lookup) {}

    // Commit the ambiguous state before doing network I/O. A replacement always looks up first.
    @Scheduled(fixedDelayString="${ledger.poll-ms:250}")
    void tick() throws Exception {
        db.update("""
            UPDATE jobs SET state='unknown',lease_owner=NULL,updated_at=clock_timestamp()
            WHERE state='submitted' AND attempts>=8 AND lease_expires_at<=clock_timestamp()
            """);
        var claimed = db.query("""
            WITH candidate AS (
              SELECT id,state FROM jobs WHERE state='queued' OR
                (state IN ('submitted','unknown') AND attempts<8 AND lease_expires_at<=clock_timestamp())
              ORDER BY updated_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
            ) UPDATE jobs j SET state='submitted',lease_owner=?,attempts=attempts+1,
                lease_expires_at=clock_timestamp()+interval '15 seconds',fence=fence+1,updated_at=clock_timestamp()
              FROM candidate WHERE j.id=candidate.id RETURNING j.id,j.operation_id,j.payload::text,
                j.fence,candidate.state<>'queued' AS lookup
            """, (rs,n)->new Claim(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),
                rs.getString(3),rs.getLong(4),rs.getBoolean(5)), owner);
        if (claimed.isEmpty()) return;
        Claim job=claimed.getFirst();
        JsonNode body=json.readTree(job.payload());
        String digest;
        try {
            digest=PostingDigest.digest(body,json);
            if (!job.operation().toString().equals(body.path("operation_id").asText()))
                throw new IllegalArgumentException("mismatched operation ID");
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            finish(job,"failed",null);
            return;
        }
        try {
            boolean lookup=job.lookup() && !blindRetry;
            HttpResponse<String> res=request(job,lookup);
            if (lookup && res.statusCode()==404) res=request(job,false);
            if (res.statusCode()==409 || res.statusCode()==422) {
                finish(job,res.statusCode()==409?"conflict":"failed",null);
            } else if (res.statusCode()==200 || res.statusCode()==201) {
                JsonNode receipt=json.readTree(res.body());
                if (receipt==null || !receipt.path("ledger_seq").isIntegralNumber()
                        || !"posted".equals(receipt.path("status").asText())) {
                    finish(job,"unknown",null);
                } else {
                    boolean matches=digest.equals(receipt.path("request_digest").asText())
                        && job.operation().toString().equals(receipt.path("operation_id").asText());
                    finish(job,matches?"done":"conflict",res.body());
                }
            } else finish(job,"unknown",null);
        } catch (IOException e) {
            finish(job,"unknown",null);
        }
    }
    private HttpResponse<String> request(Claim job,boolean lookup) throws IOException,InterruptedException {
        URI uri=lookup?URI.create(endpoint+"/"+job.operation()):endpoint;
        var builder=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(4));
        if (lookup) builder.GET();
        else builder.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(job.payload()));
        return http.send(builder.build(),HttpResponse.BodyHandlers.ofString());
    }
    private void finish(Claim job,String state,String receipt) {
        transactions.executeWithoutResult(tx -> db.update("""
            UPDATE jobs SET state=?,result=?::jsonb,lease_owner=NULL,updated_at=clock_timestamp(),
              lease_expires_at=CASE WHEN ?='unknown' THEN clock_timestamp()+interval '5 seconds' END
            WHERE id=? AND fence=? AND lease_owner=? AND state='submitted' AND lease_expires_at>clock_timestamp()
            """,state,receipt,state,job.job(),job.fence(),owner));
    }
}
