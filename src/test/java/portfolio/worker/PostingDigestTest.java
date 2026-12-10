package portfolio.worker;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import org.junit.jupiter.api.Test;

/** The shared contract's digest vectors, read from contract/fixtures/operations.json. */
class PostingDigestTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void reproducesEverySharedDigestVector() throws Exception {
        JsonNode vectors = mapper.readTree(new File("contract/fixtures/operations.json")).get("vectors");
        assertEquals(3, vectors.size());
        for (JsonNode v : vectors) {
            assertEquals(v.get("sha256").asText(), PostingDigest.digest(v.get("request"), mapper), v.get("name").asText());
        }
    }
}
