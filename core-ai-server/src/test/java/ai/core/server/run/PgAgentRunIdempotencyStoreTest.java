package ai.core.server.run;

import ai.core.server.domain.AgentRunRequestRecord;
import core.framework.internal.db.DatabaseImpl;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
@EnabledIfEnvironmentVariable(named = "CORE_AI_PG_TEST_URL", matches = ".+")
class PgAgentRunIdempotencyStoreTest {
    private static final DatabaseImpl DATABASE = PgAgentRunStoreTest.Schema.database("agent-run-request-test");

    @AfterAll
    static void closeDatabase() {
        DATABASE.close();
    }

    private final PgAgentRunIdempotencyStore store = new PgAgentRunIdempotencyStore();
    private final ZonedDateTime now = ZonedDateTime.now().truncatedTo(ChronoUnit.SECONDS);

    @BeforeEach
    void setUp() {
        store.database = DATABASE;
        DATABASE.execute("DELETE FROM app.agent_run_requests");
    }

    @Test
    void scopedClaimsExpireAndStaleRollbackCannotDeleteRenewal() {
        assertTrue(store.tryInsert(request("first", "one", "a", now)));
        assertTrue(store.tryInsert(request("second", "two", "a", now)));
        assertTrue(store.tryInsert(request("third", "one", "b", now)));
        assertFalse(store.tryInsert(request("duplicate", "one", "a", now)));
        var expiry = now.plusHours(24);
        var renewal = request("new", "one", "a", expiry);
        assertFalse(store.replaceIfExpired(renewal, expiry.minusSeconds(1)));
        assertTrue(store.replaceIfExpired(renewal, expiry));
        assertFalse(store.deleteByKeyAndRunId("one", "a", "key", "first"));
        assertEquals(2, store.deleteExpired(expiry));
        var stored = store.find("one", "a", "key").orElseThrow();
        assertEquals("new", stored.runId);
        assertEquals(renewal.payloadHash, stored.payloadHash);
        assertEquals(renewal.expiresAt.toInstant(), stored.expiresAt.toInstant());
        assertTrue(store.deleteByKeyAndRunId("one", "a", "key", "new"));
        assertTrue(store.find("one", "a", "key").isEmpty());
    }

    @Test
    void concurrentWritersOnlyClaimAndRenewOnce() {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var inserts = IntStream.range(0, 12).mapToObj(i -> CompletableFuture.supplyAsync(
                () -> store.tryInsert(request("first-" + i, "one", "a", now)), pool)).toList();
            assertEquals(1, inserts.stream().filter(CompletableFuture::join).count());
            var expiry = now.plusHours(24);
            var renewals = IntStream.range(0, 12).mapToObj(i -> CompletableFuture.supplyAsync(
                () -> store.replaceIfExpired(request("new-" + i, "one", "a", expiry), expiry), pool)).toList();
            assertEquals(1, renewals.stream().filter(CompletableFuture::join).count());
            assertTrue(store.find("one", "a", "key").orElseThrow().runId.startsWith("new-"));
        }
    }

    private AgentRunRequestRecord request(String runId, String caller, String agent, ZonedDateTime created) {
        var request = new AgentRunRequestRecord();
        request.id = "receipt-" + runId;
        request.callerUserId = caller;
        request.agentId = agent;
        request.idempotencyKey = "key";
        request.payloadHash = "hash-" + runId;
        request.runId = runId;
        request.createdAt = created;
        request.expiresAt = created.plusHours(24);
        return request;
    }
}
