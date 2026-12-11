package portfolio.worker;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** M4 seeded scenario (seed 42, 12 jobs, half the first responses dropped after commit): blind retry (re-POST) after an unknown outcome. */
@Testcontainers
@ActiveProfiles("delivery")
@DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "ledger.retry-policy=blind")
class RetryPolicyBlindTest {
    @Container @ServiceConnection
    static PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:16");
    static final DeliveryRecoveryTest.FakeLedger ledger = DeliveryRecoveryTest.FakeLedger.start();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("ledger.url", ledger::url);
        r.add("ledger.poll-ms", () -> "50");
    }

    @AfterAll static void stop() { ledger.server.stop(0); }

    @Autowired JdbcTemplate sql;

    @Test
    void blindRetryIsSafeOnlyBecauseTheLedgerIsIdempotent() throws Exception {
        var idem = RetryPolicyScenario.run(sql, ledger, false, 42, 12, 0.5);
        assertTrue(idem.dropped() > 0, idem.toString());
        assertEquals(0, idem.duplicateEffects(), idem.toString());
        assertEquals(0, idem.unresolved(), idem.toString());
        assertEquals(idem.jobs() + idem.dropped(), idem.posts(), "one extra POST per lost response: " + idem);
        assertEquals(0, idem.gets(), idem.toString());

        var nonIdem = RetryPolicyScenario.run(sql, ledger, true, 42, 12, 0.5);
        assertEquals(nonIdem.dropped(), nonIdem.duplicateEffects(), "counterexample: every lost response posts twice: " + nonIdem);
        System.out.println("M4 blind idempotent=" + idem + " nonIdempotent=" + nonIdem);
    }
}
