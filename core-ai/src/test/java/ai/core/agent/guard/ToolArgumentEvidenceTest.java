package ai.core.agent.guard;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * @author Lim Chen
 */
class ToolArgumentEvidenceTest {
    private static final String FIRST = "{\"key\":\"x\",\"opts\":[{\"a\":1,\"b\":2},3]}";

    private static CompletionResponse lookup(String id, String arguments) {
        var call = FunctionCall.of(id, "function", "lookup", arguments);
        var message = Message.of(RoleType.ASSISTANT, null, null, null, List.of(call));
        return CompletionResponse.of(List.of(Choice.of(FinishReason.TOOL_CALLS, message)), new Usage(5, 2, 7));
    }

    @Test
    void bothGradersOnlyReceiveLatestEquivalentReadAcrossARevision() {
        verifyRevision("{\"opts\":[{\"b\":2,\"a\":1},3],\"key\":\"x\"}", List.of("42"));
        verifyRevision("{\"key\":\"y\",\"opts\":[{\"a\":1,\"b\":2},3]}", List.of("41", "42"));
        verifyRevision("{\"key\":\"x\",\"opts\":[3,{\"a\":1,\"b\":2}]}", List.of("41", "42"));
    }

    private void verifyRevision(String second, List<String> expected) {
        var count = new AtomicInteger(40);
        var tool = new ToolCall("lookup", "Read the count", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                return ToolCallResult.completed(Integer.toString(count.incrementAndGet()));
            }
        };
        var messages = new ArrayList<String>();
        var model = new MockLLMProvider() {
            @Override
            protected CompletionResponse doCompletion(CompletionRequest request) {
                if ("judge".equals(request.model)) messages.add(request.messages.getLast().getTextContent());
                return super.doCompletion(request);
            }
        };
        model.addResponses(lookup("old", FIRST), LlmJudgeGraderTest.response("41"), LlmJudgeGraderTest.response(LlmJudgeGraderTest.FAIL),
            lookup("new", second), LlmJudgeGraderTest.response("42"), LlmJudgeGraderTest.response(LlmJudgeGraderTest.PASS));
        var context = ExecutionContext.empty();
        context.setDecisionProvider(request -> {
            messages.add(request.state());
            return DecisionGraderTest.decision("FAIL", 0.1);
        });
        var config = TieredOutcomeGraderTest.config(GraderMode.DECISION_WITH_LLM_FALLBACK, OnGraderError.FAIL_CLOSED, null, 100);
        var agent = Agent.builder().llmProvider(model).model("main").compression(false).toolCalls(List.of(tool))
            .completionGuard(new OutcomeRubricGuard(config)).build();
        assertEquals("42", agent.run("Read", context));
        var history = RunHarnessState.of(context).evidenceCollector().snapshot();
        assertEquals(List.of("41", "42"), history.stream().map(ToolEvidenceRecord::rawResult).toList());
        assertFalse(history.getFirst().argsSummary().contains("opts"));
        assertEquals(4, messages.size());
        for (var request : messages.subList(2, 4)) {
            var envelope = JsonUtil.fromJson(JsonNode.class, request);
            assertEquals(2, envelope.path("tools_called").size());
            assertEquals(expected, envelope.path("tool_evidence").findValuesAsText("result"));
            assertEquals("new", envelope.get("tool_evidence").get(expected.size() - 1).path("tool_call_id").asText());
        }
    }
}
