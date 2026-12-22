package ai.core.server.api;

import ai.core.api.server.agent.AgentBudgetConfigView;
import ai.core.api.server.agent.AgentDefinitionView;
import ai.core.api.server.agent.AgentDoomLoopConfigView;
import ai.core.api.server.agent.AgentImportConfigView;
import ai.core.api.server.agent.AgentOutcomeGuardConfigView;
import ai.core.api.server.agent.AgentOutcomeProbeConfigView;
import ai.core.api.server.agent.CreateAgentRequest;
import ai.core.api.server.agent.ExportAgentResponse;
import ai.core.api.server.agent.OnGraderErrorView;
import ai.core.api.server.agent.OutcomeGraderModeView;
import ai.core.api.server.agent.OutcomeProbeTypeView;
import ai.core.api.server.agent.UpdateAgentRequest;
import ai.core.api.server.run.AgentCallRequest;
import ai.core.api.server.run.AgentCallResponse;
import ai.core.api.server.run.AgentRunDetailView;
import ai.core.api.server.run.OutcomeEvaluationView;
import ai.core.api.server.run.OutcomeGuardStatusView;
import ai.core.api.server.run.StageLatenciesView;
import ai.core.api.server.run.TriggerRunByNameRequest;
import ai.core.api.server.run.TriggerRunRequest;
import ai.core.api.server.runtime.RuntimeLimitsRequest;
import ai.core.api.server.runtime.RuntimeLimitsView;
import ai.core.api.server.runtime.RuntimeStatsView;
import core.framework.internal.json.JSONClassValidator;
import core.framework.json.JSON;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class HarnessApiDtoValidationTest {
    @Test
    void validateApiTypesWithCoreFramework() {
        for (var type : List.of(AgentCallRequest.class, AgentCallResponse.class, AgentRunDetailView.class,
                TriggerRunRequest.class, TriggerRunByNameRequest.class, OutcomeEvaluationView.class, StageLatenciesView.class,
                RuntimeLimitsRequest.class, RuntimeLimitsView.class, RuntimeStatsView.class, RuntimeStatsView.RunStats.class,
                AgentBudgetConfigView.class, AgentDoomLoopConfigView.class, AgentOutcomeGuardConfigView.class, AgentOutcomeProbeConfigView.class,
                AgentDefinitionView.class, CreateAgentRequest.class, UpdateAgentRequest.class, ExportAgentResponse.class, AgentImportConfigView.class)) {
            assertDoesNotThrow(() -> new JSONClassValidator(type).validate(), type.getName());
        }
    }

    @Test
    void requestsShareVariablesAndKeyButOnlyCallWaits() {
        var request = roundTrip(AgentCallRequest.class, """
            {"input":"query","runtime_variables":{"locale":"en"},"idempotency_key":"request","wait_timeout_seconds":60}
            """);
        assertEquals(60, request.waitTimeoutSeconds);
        assertEquals(Map.of("locale", "en"), request.runtimeVariables);
        assertEquals("request", request.idempotencyKey);
        var trigger = roundTrip(TriggerRunRequest.class, """
            {"input":"query","runtime_variables":{"locale":"en"},"idempotency_key":"request"}
            """);
        var byName = roundTrip(TriggerRunByNameRequest.class, """
            {"name":"demo","runtime_variables":{"locale":"en"},"idempotency_key":"request"}
            """);
        assertEquals(request.runtimeVariables, trigger.runtimeVariables);
        assertEquals(request.runtimeVariables, byName.runtimeVariables);
        assertEquals(request.idempotencyKey, trigger.idempotencyKey);
        assertEquals(request.idempotencyKey, byName.idempotencyKey);
    }

    @Test
    void typedConfigSurvivesCrudAndPortabilityRoundTrips() {
        var config = """
            {"name":"demo","response_schema_strict":true,"decide_fail_closed":true,
             "budget_config":{"max_tokens":2000,"max_cost_usd":0.5,"max_time_seconds":120},
             "doom_loop_config":{"enabled":true,"window_size":5,"threshold":3},
             "outcome_guard":{"enabled":true,"rubric_ref":"skill/path","grader_mode":"LLM_ONLY","on_grader_error":"FAIL_CLOSED",
              "probes":[{"name":"sample","type":"choice","criteria":{"ok":"valid"}}],"llm_config":{"option":"value"}}}
            """;
        var create = roundTrip(CreateAgentRequest.class, config);
        assertEquals(OutcomeGraderModeView.LLM_ONLY, create.outcomeGuard.graderMode);
        assertEquals(OnGraderErrorView.FAIL_CLOSED, create.outcomeGuard.onGraderError);
        assertEquals(OutcomeProbeTypeView.CHOICE, create.outcomeGuard.probes.getFirst().type);
        assertEquals(Map.of("ok", "valid"), create.outcomeGuard.probes.getFirst().criteria);
        assertEquals(Map.of("option", "value"), create.outcomeGuard.llmConfig);
        assertNull(create.outcomeGuard.agentConfig);
        assertEquals(2000L, create.budgetConfig.maxTokens);
        assertEquals(5, create.doomLoopConfig.windowSize);
        assertTrue(create.responseSchemaStrict);
        assertTrue(create.decideFailClosed);
        var expected = JSON.toJSON(create.outcomeGuard);
        assertEquals(expected, JSON.toJSON(roundTrip(UpdateAgentRequest.class, config).outcomeGuard));
        assertEquals(expected, JSON.toJSON(roundTrip(AgentDefinitionView.class, config).outcomeGuard));
        var exported = roundTrip(ExportAgentResponse.class, config);
        assertEquals(expected, JSON.toJSON(roundTrip(AgentImportConfigView.class, JSON.toJSON(exported)).outcomeGuard));
    }

    @Test
    void synchronousAndPollResponsesKeepTypedEvaluation() {
        var response = roundTrip(AgentCallResponse.class, """
            {"status":"COMPLETED","trace_id":"trace","token_usage":{"cached":50},"budget_exhausted":false,"cost_usd":0.08,
             "stage_latencies_ms":{"total_ms":123},"outcome_evaluation":{"status":"SATISFIED","schema_valid":true,
             "grader_mode":"DECISION_ONLY","probe_scores":{"example":0.95},"failed_criteria":[]}}
            """);
        assertEquals(OutcomeGuardStatusView.SATISFIED, response.outcomeEvaluation.status);
        assertEquals(OutcomeGraderModeView.DECISION_ONLY, response.outcomeEvaluation.graderMode);
        assertEquals(Map.of("example", 0.95), response.outcomeEvaluation.probeScores);
        var detail = roundTrip(AgentRunDetailView.class, JSON.toJSON(response));
        assertEquals("trace", detail.traceId);
        assertEquals(50L, detail.tokenUsage.get("cached"));
        assertEquals(123L, detail.stageLatenciesMs.totalMs);
        assertEquals(0.08, detail.costUsd);
        assertEquals(Boolean.FALSE, detail.budgetExhausted);
        assertEquals(JSON.toJSON(response.outcomeEvaluation), JSON.toJSON(detail.outcomeEvaluation));
    }

    @Test
    void limitsAndCounters() {
        var request = roundTrip(RuntimeLimitsRequest.class, "{\"max_concurrent_runs_per_pod\":50}");
        assertEquals(50, roundTrip(RuntimeLimitsView.class, JSON.toJSON(request)).maxConcurrentRunsPerPod);
        var stats = roundTrip(RuntimeStatsView.class, """
            {"runs":{"max_concurrent":50,"idempotency_hit_total":2,"outcome_guard_verdicts":{"SATISFIED":3},"json_schema_guard_retry_total":1}}
            """);
        assertEquals(50, stats.runs.maxConcurrent);
        assertEquals(2L, stats.runs.idempotencyHitTotal);
        assertEquals(Map.of("SATISFIED", 3L), stats.runs.outcomeGuardVerdicts);
        assertEquals(1L, stats.runs.jsonSchemaGuardRetryTotal);
    }

    private <T> T roundTrip(Class<T> type, String json) {
        var value = JSON.fromJSON(type, json);
        return JSON.fromJSON(type, JSON.toJSON(value));
    }
}
