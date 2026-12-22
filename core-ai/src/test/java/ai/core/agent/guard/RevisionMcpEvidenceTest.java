package ai.core.agent.guard;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionType;
import ai.core.decision.DecisionUsage;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.mcp.client.McpClientManager;
import ai.core.tool.ToolCallParameter;
import ai.core.tool.ToolCallResult;
import ai.core.tool.mcp.McpToolCall;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author Lim Chen
 */
class RevisionMcpEvidenceTest {
    private static final String NONCE = "86412974053167";
    private static final String SCHEMA = """
        {"type":"object","required":["count","reference"],
         "properties":{"count":{"type":"integer"},"reference":{"type":"integer"}}}
        """;

    private static CompletionResponse lookup(String id) {
        var call = FunctionCall.of(id, "function", "lookup", "{}");
        var message = Message.of(RoleType.ASSISTANT, "checking the source", null, null, List.of(call));
        return CompletionResponse.of(List.of(Choice.of(FinishReason.TOOL_CALLS, message)), new Usage(4, 2, 6));
    }

    private static String reading(int count) {
        return "{\"count\":" + count + ",\"reference\":" + NONCE + "}";
    }

    @Test
    void revisionCanRefreshMcpEvidenceAndBothGradersSeeOnlyTheLatestPublicValues() {
        var transport = mock(McpClientManager.class);
        when(transport.safeCallTool("source", "lookup", JsonUtil.toJson(Map.of("run_nonce", NONCE))))
            .thenReturn(ToolCallResult.completed(reading(41)), ToolCallResult.completed(reading(42)));
        var nonce = ToolCallParameter.builder().name("run_nonce").classType(String.class).required(Boolean.TRUE).build();
        var tool = McpToolCall.builder().serverName("source").mcpClientManager(transport)
            .name("lookup").description("Read the latest count").parameters(List.of(nonce)).build();
        var decisions = new ArrayList<String>();
        var judgments = new ArrayList<String>();
        var model = new MockLLMProvider() {
            @Override
            protected CompletionResponse doCompletion(CompletionRequest request) {
                if ("judge".equals(request.model)) judgments.add(request.messages.getLast().getTextContent());
                return super.doCompletion(request);
            }
        };
        model.addResponses(lookup("first"), LlmJudgeGraderTest.response(reading(41)), LlmJudgeGraderTest.response(LlmJudgeGraderTest.FAIL),
            lookup("refresh"), LlmJudgeGraderTest.response(reading(42)), LlmJudgeGraderTest.response(LlmJudgeGraderTest.PASS));
        var context = ExecutionContext.builder().customVariable("run_nonce", NONCE).build();
        context.setDecisionProvider(request -> {
            decisions.add(request.state());
            var answer = new DecisionAnswer("current", DecisionType.NOUL, 0.98, null, null, null, null, null);
            return new DecisionResponse(Map.of("current", answer), "decision", new DecisionUsage(4, 1));
        });
        var probe = new OutcomeProbe("current", OutcomeProbeType.NOUL, "Is this current?", null, null, "false", 0.5, null, null);
        var config = new OutcomeRubricGuardConfig("Verify the count", List.of(probe), SCHEMA, List.of("lookup"),
            GraderMode.DECISION_WITH_LLM_FALLBACK, null, null, null, "judge", 2, OnGraderError.FAIL_CLOSED, List.of("$.count>=40"), null);
        var agent = Agent.builder().llmProvider(model).model("main").compression(false).toolCalls(List.of(tool))
            .responseSchema(SCHEMA, true).completionGuard(new OutcomeRubricGuard(config)).build();
        assertEquals(reading(42), agent.run("Read the count", context));
        var state = RunHarnessState.of(context);
        var verdict = state.outcomeGuardResult();
        assertEquals(GuardStatus.SATISFIED, verdict.status());
        assertTrue(verdict.schemaValid());
        assertEquals(2, verdict.iterationsUsed());
        assertEquals(Map.of("current", 0.98), verdict.probeScores());
        assertEquals(List.of(reading(41), reading(42)), state.evidenceCollector().snapshot().stream().map(ToolEvidenceRecord::rawResult).toList());
        for (var envelopes : List.of(decisions, judgments)) {
            assertEquals(2, envelopes.size());
            assertReview(envelopes.getFirst(), 1, "first", 41);
            assertReview(envelopes.getLast(), 2, "refresh", 42);
        }
        assertEquals("detail", JsonUtil.fromJson(JsonNode.class, judgments.getLast()).at("/prior_failed_criteria/0").asText());
    }

    private void assertReview(String message, int calls, String latestId, int count) {
        var envelope = JsonUtil.fromJson(JsonNode.class, message);
        assertEquals("Read the count", envelope.path("task_input").asText());
        assertEquals(calls, envelope.path("tools_called").size());
        assertEquals(1, envelope.path("tool_evidence").size());
        assertEquals(latestId, envelope.at("/tool_evidence/0/tool_call_id").asText());
        for (var path : List.of("/candidate_output", "/tool_evidence/0/result")) {
            var value = JsonUtil.fromJson(JsonNode.class, envelope.at(path).asText());
            assertEquals(count, value.path("count").intValue());
        }
        assertFalse(message.contains(NONCE));
        assertFalse(message.contains("checking the source"));
    }
}
