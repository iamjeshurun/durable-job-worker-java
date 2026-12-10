package portfolio.worker;

import com.fasterxml.jackson.databind.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.LocalDate;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("fixture")
@RequestMapping("/api/operations")
class FixtureLedger {
    private final ObjectMapper mapper;
    private final Map<String,Receipt> posted = new HashMap<>();
    FixtureLedger(ObjectMapper mapper) { this.mapper = mapper; }
    record Receipt(String operation_id,String status,String request_digest,long ledger_seq) {}
    @PostMapping
    synchronized ResponseEntity<?> post(@RequestBody JsonNode body) throws Exception {
        String hash;
        try { hash=PostingDigest.digest(body, mapper); } catch (IllegalArgumentException | java.time.DateTimeException e) {
            return ResponseEntity.unprocessableEntity().body(Map.of("error","invalid_operation"));
        }
        String id=body.get("operation_id").asText();
        Receipt previous=posted.get(id);
        if(previous!=null) {
            if(previous.request_digest().equals(hash)) return ResponseEntity.ok(previous);
            return ResponseEntity.status(409).body(Map.of("error","operation_id_conflict"));
        }
        Receipt receipt=new Receipt(id,"posted",hash,posted.size()+1L);
        posted.put(id,receipt);
        return ResponseEntity.status(201).body(receipt);
    }
    @GetMapping("/{id}")
    synchronized ResponseEntity<?> lookup(@PathVariable String id) {
        if(posted.containsKey(id)) return ResponseEntity.ok(posted.get(id));
        return ResponseEntity.status(404).body(Map.of("error","operation_not_found"));
    }
}
