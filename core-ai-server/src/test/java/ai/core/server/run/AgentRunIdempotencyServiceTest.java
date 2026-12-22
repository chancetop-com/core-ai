package ai.core.server.run;

import ai.core.api.server.run.LLMCallRequest;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentRunRequestRecord;
import ai.core.server.domain.TriggerType;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.runtime.CapacityExceededException;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * @author Lim Chen
 */
class AgentRunIdempotencyServiceTest {
    private final AgentRunIdempotencyService service = new AgentRunIdempotencyService();
    private final Receipts store = new Receipts();
    private final AtomicInteger starts = new AtomicInteger();

    AgentRunIdempotencyServiceTest() {
        service.store = store;
        service.runs = mock(AgentRunStore.class);
        service.transitions = AgentRunLifecycleTransitions.withoutEvents(service.runs);
        service.counters = new RunHarnessCounters();
    }

    @Test
    void canonicalHashIgnoresMapOrderAndDistinguishesPayloadAndAttachments() {
        var vars = new LinkedHashMap<String, String>();
        vars.put("z", "42");
        vars.put("a", "1");
        var first = AgentRunIdempotencyService.payloadHash("task", vars, null);
        assertEquals(first, AgentRunIdempotencyService.payloadHash("task", vars.reversed(), List.of()));
        assertNotEquals(first, AgentRunIdempotencyService.payloadHash("task ", vars, null));
        var attachment = new LLMCallRequest.Attachment();
        attachment.type = LLMCallRequest.AttachmentType.IMAGE;
        attachment.data = "content";
        var attached = AgentRunIdempotencyService.payloadHash("task", vars, List.of(attachment));
        assertNotEquals(first, attached);
        attachment.data = "new content";
        assertNotEquals(attached, AgentRunIdempotencyService.payloadHash("task", vars, List.of(attachment)));
    }

    @Test
    void validatesBytesAndReservedOrMissingNamesAndValues() {
        var vars = new HashMap<String, String>();
        for (int i = 0; i < 32; i++) vars.put("key-" + i, "value");
        assertDoesNotThrow(() -> AgentRunIdempotencyService.validate(vars, null));
        vars.put("extra", "value");
        assertThrows(BadRequestException.class, () -> AgentRunIdempotencyService.validate(vars, null));
        vars.clear();
        vars.put("key", null);
        assertThrows(BadRequestException.class, () -> AgentRunIdempotencyService.validate(vars, "k"));
        assertThrows(BadRequestException.class, () -> AgentRunIdempotencyService.validate(Map.of("__state", "v"), "k"));
        assertThrows(BadRequestException.class, () -> AgentRunIdempotencyService.validate(Map.of("k", "🌐".repeat(4096)), "k"));
        assertDoesNotThrow(() -> AgentRunIdempotencyService.validate(Map.of("k", "a".repeat(16376)), "k"));
        assertThrows(BadRequestException.class, () -> AgentRunIdempotencyService.validate(null, " "));
        assertThrows(BadRequestException.class, () -> AgentRunIdempotencyService.validate(null, "a\nb"));
    }

    @Test
    void concurrentDuplicatesAreSubmittedOnceAndConflictsAndScopesAreIndependent() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = IntStream.range(0, 20).mapToObj(i -> pool.submit(() -> submit("caller", "agent", "task", "v", false))).toList();
            var id = results.getFirst().get();
            for (var result : results) assertEquals(id, result.get());
            assertEquals(1, starts.get());
            assertEquals(19, service.counters.idempotencyHits());
            verify(service.runs, times(1)).insert(any());
            var error = assertThrows(ConflictException.class, () -> submit("caller", "agent", "different", "v", false));
            assertEquals("IDEMPOTENCY_CONFLICT", error.errorCode());
            assertThrows(ConflictException.class, () -> submit("caller", "agent", "task", "other", false));
            assertNotEquals(id, submit("other", "agent", "task", "v", false));
            assertNotEquals(id, submit("caller", "other", "task", "v", false));
            assertEquals(3, starts.get());
        }
    }

    @Test
    void expiryCleanupAndQueueRefusalPermitSafeReuse() {
        assertThrows(CapacityExceededException.class, () -> submit("caller", "agent", "task", "v", true));
        assertTrue(store.rows.isEmpty());
        var first = submit("caller", "agent", "task", "v", false);
        var row = store.find("caller", "agent", "key").orElseThrow();
        assertEquals(row.createdAt.plusHours(24), row.expiresAt);
        row.expiresAt = ZonedDateTime.now().minusMinutes(1);
        assertNotEquals(first, submit("caller", "agent", "task", "other", false));
        var cleanup = new AgentRunIdempotencyCleanupJob();
        cleanup.store = store;
        cleanup.execute(null);
        assertEquals(1, store.rows.size());
        store.find("caller", "agent", "key").orElseThrow().expiresAt = ZonedDateTime.now().minusSeconds(5);
        cleanup.execute(null);
        assertTrue(store.rows.isEmpty());
    }

    private String submit(String user, String agent, String input, String value, boolean full) {
        var run = new AgentRun();
        run.id = UUID.randomUUID().toString();
        run.agentId = agent;
        run.userId = user;
        var params = new RunParams(null, input, TriggerType.API, user, null, Map.of("var", value), null, null, null);
        return service.submit(run, params, "key", () -> {
            assertNull(run.idempotencyKey);
            if (full) throw new CapacityExceededException("run_queue", 30, "full");
            starts.incrementAndGet();
            service.completions.complete(run.id);
            return run.id;
        });
    }

    static final class Receipts implements AgentRunIdempotencyStore {
        private final Map<List<String>, AgentRunRequestRecord> rows = new ConcurrentHashMap<>();

        @Override
        public boolean tryInsert(AgentRunRequestRecord request) {
            return rows.putIfAbsent(List.of(request.callerUserId, request.agentId, request.idempotencyKey), request) == null;
        }

        @Override
        public Optional<AgentRunRequestRecord> find(String caller, String agent, String key) {
            return Optional.ofNullable(rows.get(List.of(caller, agent, key)));
        }

        @Override
        public boolean replaceIfExpired(AgentRunRequestRecord request, ZonedDateTime now) {
            var key = List.of(request.callerUserId, request.agentId, request.idempotencyKey);
            return request.equals(rows.computeIfPresent(key, (scope, prior) -> prior.expiresAt.isAfter(now) ? prior : request));
        }

        @Override
        public boolean deleteByKeyAndRunId(String caller, String agent, String key, String runId) {
            return rows.computeIfPresent(List.of(caller, agent, key), (scope, prior) -> prior.runId.equals(runId) ? null : prior) == null;
        }

        @Override
        public int deleteExpired(ZonedDateTime now) {
            int before = rows.size();
            rows.values().removeIf(row -> !row.expiresAt.isAfter(now));
            return before - rows.size();
        }
    }
}
