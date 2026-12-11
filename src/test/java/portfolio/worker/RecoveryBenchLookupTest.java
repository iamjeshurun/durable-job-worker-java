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

/** M4 timed run for the lookup policy; skipped unless -Dm4=true. */
@Testcontainers
@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "m4", matches = "true")
@ActiveProfiles("delivery")
@DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "ledger.retry-policy=lookup")
class RecoveryBenchLookupTest {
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
    void timedRun() throws Exception {
        RecoveryBenchmark.run("lookup", sql, ledger);
    }
}
