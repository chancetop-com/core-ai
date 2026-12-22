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
import ai.core.mcp.client.McpClientManager;
import ai.core.tool.ToolCallParameter;
import ai.core.tool.ToolCallResult;
import ai.core.tool.mcp.McpToolCall;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Lim Chen
 */
class EffectiveToolEvidenceTest {
    private static final String ARGUMENTS = "{\"key\":\"x\"}";

    private static CompletionResponse lookup(String id, String arguments) {
        var call = FunctionCall.of(id, "function", "lookup", arguments);
        var message = Message.of(RoleType.ASSISTANT, null, null, null, List.of(call));
        return CompletionResponse.of(List.of(Choice.of(FinishReason.TOOL_CALLS, message)), new Usage(5, 2, 7));
    }

    @Test
    void bothGradersUseLatestReadingWhenOptionalNullIsOmittedOnTheWire() {
        var transport = mock(McpClientManager.class);
        when(transport.safeCallTool("source", "lookup", ARGUMENTS))
            .thenReturn(ToolCallResult.completed("41"), ToolCallResult.completed("42"));
        var key = ToolCallParameter.builder().name("key").classType(String.class).required(Boolean.TRUE).build();
        var scope = ToolCallParameter.builder().name("scope").classType(String.class).required(Boolean.FALSE).build();
        var tool = McpToolCall.builder().serverName("source").mcpClientManager(transport)
            .name("lookup").description("Read the count").parameters(List.of(key, scope)).build();
        var decisions = new ArrayList<String>();
        var judgments = new ArrayList<String>();
        var context = ExecutionContext.empty();
        context.setDecisionProvider(request -> {
            decisions.add(request.state());
            return DecisionGraderTest.decision("FAIL", 0.1);
        });
        var model = new MockLLMProvider() {
            @Override
            protected CompletionResponse doCompletion(CompletionRequest request) {
                if ("judge".equals(request.model)) judgments.add(request.messages.getLast().getTextContent());
                return super.doCompletion(request);
            }
        };
        model.addResponses(lookup("first", ARGUMENTS), LlmJudgeGraderTest.response("41"), LlmJudgeGraderTest.response(LlmJudgeGraderTest.FAIL),
            lookup("refresh", "{\"key\":\"x\",\"scope\":null}"), LlmJudgeGraderTest.response("42"), LlmJudgeGraderTest.response(LlmJudgeGraderTest.PASS));
        var config = TieredOutcomeGraderTest.config(GraderMode.DECISION_WITH_LLM_FALLBACK, OnGraderError.FAIL_CLOSED, null, 100);
        var agent = Agent.builder().llmProvider(model).model("main").compression(false).toolCalls(List.of(tool))
            .completionGuard(new OutcomeRubricGuard(config)).build();
        assertEquals("42", agent.run("Read the latest count", context));
        verify(transport, times(2)).safeCallTool("source", "lookup", ARGUMENTS);
        var history = RunHarnessState.of(context).evidenceCollector().snapshot();
        assertEquals(List.of("41", "42"), history.stream().map(ToolEvidenceRecord::rawResult).toList());
        assertAll(() -> assertFresh("Decision", decisions), () -> assertFresh("LLM", judgments));
    }

    private void assertFresh(String grader, List<String> messages) {
        assertEquals(2, messages.size(), grader);
        var envelope = JsonUtil.fromJson(JsonNode.class, messages.getLast());
        assertEquals(2, envelope.path("tools_called").size(), grader);
        assertEquals(List.of("42"), envelope.path("tool_evidence").findValuesAsText("result"), grader);
        assertEquals("refresh", envelope.at("/tool_evidence/0/tool_call_id").asText(), grader);
    }
}
