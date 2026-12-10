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
    record Line(String account,String direction,long amount) {}
    private static final Comparator<Line> ORDER = Comparator.comparing(Line::account)
        .thenComparing(Line::direction).thenComparingLong(Line::amount);
    private static void check(boolean ok) { if (!ok) throw new IllegalArgumentException(); }
    private static void keys(JsonNode obj,String... names) {
        check(obj.isObject() && obj.size()==names.length);
        for(String name:names) check(obj.hasNonNull(name));
    }
    private String digest(JsonNode body) throws Exception {
        keys(body,"operation_id","currency","effective_date","entries");
        String id=body.get("operation_id").asText(), date=body.get("effective_date").asText();
        check(UUID.fromString(id).toString().equals(id) && body.get("currency").asText().equals("USD"));
        check(date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") && LocalDate.parse(date).getYear()>0);
        JsonNode entries=body.get("entries");
        check(entries.isArray() && entries.size()>=2);
        var lines=new ArrayList<Line>();
        BigInteger balance=BigInteger.ZERO;
        for(JsonNode entry:entries) {
            keys(entry,"account","direction","amount_cents");
            String account=entry.get("account").asText(), direction=entry.get("direction").asText();
            JsonNode amount=entry.get("amount_cents");
            check(Set.of("CASH","CLEARING").contains(account) && Set.of("debit","credit").contains(direction));
            check(amount.isIntegralNumber() && amount.canConvertToLong() && amount.longValue()>0);
            lines.add(new Line(account,direction,amount.longValue()));
            balance=balance.add(direction.equals("debit")?amount.bigIntegerValue():amount.bigIntegerValue().negate());
        }
        check(balance.signum()==0);
        var canonical=lines.stream().sorted(ORDER).map(l->List.of(l.account(),l.direction(),l.amount())).toList();
        byte[] bytes=mapper.writeValueAsBytes(List.of("USD",date,canonical));
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    @PostMapping
    synchronized ResponseEntity<?> post(@RequestBody JsonNode body) throws Exception {
        String hash;
        try { hash=digest(body); } catch (IllegalArgumentException | java.time.DateTimeException e) {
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
