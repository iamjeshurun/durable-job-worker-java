package portfolio.worker;

import com.fasterxml.jackson.databind.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.LocalDate;
import java.util.*;
final class PostingDigest {
    record Line(String account,String direction,long amount) {}
    private static final Comparator<Line> ORDER = Comparator.comparing(Line::account)
        .thenComparing(Line::direction).thenComparingLong(Line::amount);
    private static void check(boolean ok) { if (!ok) throw new IllegalArgumentException(); }
    private static void keys(JsonNode obj,String... names) {
        check(obj.isObject() && obj.size()==names.length);
        for(String name:names) check(obj.hasNonNull(name));
    }
    static String digest(JsonNode body, ObjectMapper mapper) throws Exception {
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
}
