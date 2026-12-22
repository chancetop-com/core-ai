package ai.core.server.run;

import ai.core.server.domain.AgentRun;
import ai.core.server.domain.OutcomeEvaluationRecord;
import ai.core.server.domain.OutcomeGuardStatus;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.StageLatenciesRecord;
import ai.core.server.domain.TokenUsage;
import ai.core.utils.JsonUtil;
import core.framework.db.Database;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Lim Chen
 */
class PgAgentRunStoreUnitTest {
    private final PgAgentRunStore store = new PgAgentRunStore();

    PgAgentRunStoreUnitTest() {
        store.database = mock(Database.class);
    }

    @Test
    void writesBindEachColumnAndProtectConcurrentFinalization() {
        var run = completedRun();
        when(store.database.execute(anyString(), any(Object[].class))).thenReturn(1, 1, 1, 1, 0);

        store.insert(run);
        assertTrue(store.insertIfIdempotencyAbsent(run));
        store.replace(run);
        assertTrue(store.replaceIfUnfinished(run));
        assertFalse(store.replaceIfUnfinished(run));

        var sql = ArgumentCaptor.forClass(String.class);
        var values = ArgumentCaptor.forClass(Object[].class);
        verify(store.database, times(5)).execute(sql.capture(), values.capture());
        var statements = sql.getAllValues();
        assertTrue(statements.get(1).contains("ON CONFLICT (idempotency_key) WHERE idempotency_key IS NOT NULL DO NOTHING"));
        assertTrue(statements.get(2).endsWith(" WHERE id = ?"));
        assertTrue(statements.get(3).endsWith(" WHERE id = ? AND status IN (?, ?)"));
        assertTrue(statements.get(3).contains("jsonb_array_length"));
        assertFalse(statements.get(3).contains("idempotency_key ="));
        var offsets = List.of(16, 16, 15, 12, 12);
        for (int i = 0; i < statements.size(); i++) {
            var statement = statements.get(i);
            var params = values.getAllValues().get(i);
            assertEquals(statement.chars().filter(c -> c == '?').count(), params.length);
            var offset = offsets.get(i);
            assertTrue(statement.contains(i < 2
                ? "outcome_evaluation, stage_latencies_ms, cached_tokens, cost_usd, budget_exhausted"
                : "outcome_evaluation = ?::jsonb, stage_latencies_ms = ?::jsonb, cached_tokens = ?, cost_usd = ?, budget_exhausted = ?"));
            assertEquals(JsonUtil.toJson(run.outcomeEvaluation), params[offset]);
            assertEquals(JsonUtil.toJson(run.stageLatenciesMs), params[offset + 1]);
            assertEquals(123L, params[offset + 2]);
            assertEquals(0.07, params[offset + 3]);
            assertEquals(Boolean.FALSE, params[offset + 4]);
            if (i < 3) {
                assertEquals("subscription", params[offset - 9]);
                assertEquals("parent", params[offset - 8]);
                assertEquals("session", params[offset - 7]);
            }
        }
    }

    private AgentRun completedRun() {
        var run = new AgentRun();
        run.id = "run";
        run.status = RunStatus.COMPLETED;
        run.idempotencyKey = "subscription";
        run.parentRunId = "parent";
        run.parentSessionId = "session";
        run.outcomeEvaluation = new OutcomeEvaluationRecord();
        run.outcomeEvaluation.status = OutcomeGuardStatus.SATISFIED;
        run.stageLatenciesMs = new StageLatenciesRecord();
        run.stageLatenciesMs.totalMs = 35L;
        run.tokenUsage = new TokenUsage();
        run.tokenUsage.cached = 123L;
        run.costUsd = 0.07;
        run.budgetExhausted = Boolean.FALSE;
        return run;
    }

    @Test
    void structuredColumnsOverrideStaleDataAndKeepSubscriptionLinks() {
        var row = new PgAgentRunRow();
        row.data = "{\"costUsd\":99,\"tokenUsage\":{\"input\":20},\"outcomeEvaluation\":{\"schemaValid\":false}}";
        row.idempotencyKey = "key";
        row.parentRunId = "parent";
        row.parentSessionId = "session";
        row.outcomeEvaluation = "{\"schemaValid\":true,\"status\":\"SATISFIED\"}";
        row.stageLatenciesMs = "{\"llmMs\":45}";
        row.cachedTokens = 10L;
        row.costUsd = 0.2;
        row.budgetExhausted = Boolean.TRUE;
        var statement = ArgumentCaptor.forClass(String.class);
        when(store.database.selectOne(statement.capture(), eq(PgAgentRunRow.class), eq("run"))).thenReturn(Optional.of(row));
        var run = store.get("run").orElseThrow();
        assertTrue(statement.getValue().contains("outcome_evaluation::text AS outcome_evaluation, stage_latencies_ms::text AS stage_latencies_ms"));
        assertTrue(statement.getValue().contains("cached_tokens, cost_usd, budget_exhausted"));
        assertEquals("key", run.idempotencyKey);
        assertEquals("parent", run.parentRunId);
        assertEquals("session", run.parentSessionId);
        assertEquals(OutcomeGuardStatus.SATISFIED, run.outcomeEvaluation.status);
        assertTrue(run.outcomeEvaluation.schemaValid);
        assertEquals(45L, run.stageLatenciesMs.llmMs);
        assertEquals(20L, run.tokenUsage.input);
        assertEquals(10L, run.tokenUsage.cached);
        assertEquals(0.2, run.costUsd);
        assertTrue(run.budgetExhausted);
    }

    @Test
    void nullableColumnsPreserveOldRuns() {
        var row = new PgAgentRunRow();
        row.data = "{}";
        when(store.database.selectOne(anyString(), eq(PgAgentRunRow.class), eq("old"))).thenReturn(Optional.of(row));
        var run = store.get("old").orElseThrow();
        assertNull(run.outcomeEvaluation);
        assertNull(run.stageLatenciesMs);
        assertNull(run.tokenUsage);
        assertNull(run.costUsd);
        assertNull(run.budgetExhausted);
        row.cachedTokens = 0L;
        assertEquals(0L, store.get("old").orElseThrow().tokenUsage.cached);
    }
}
