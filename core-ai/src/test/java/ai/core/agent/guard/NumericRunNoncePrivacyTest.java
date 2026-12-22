package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameter;
import ai.core.tool.ToolCallResult;
import ai.core.tool.ToolExecutor;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class NumericRunNoncePrivacyTest {
    private static final String NONCE = "87432051764938";

    @Test
    void numericEchoesArePrivateInToolEvidenceAndCandidateForBothGraders() {
        var context = ExecutionContext.builder().customVariable("run_nonce", NONCE).build();
        var state = RunHarnessState.attach(context);
        var executor = new ToolExecutor(List.of(), null, ignored -> { }, () -> null);
        var parameter = ToolCallParameter.builder().name("run_nonce").required(Boolean.TRUE).build();
        var tool = new ToolCall("lookup", "Lookup", List.of(parameter)) {
            @Override
            public ToolCallResult execute(String arguments) {
                var reference = Long.parseLong(parseArguments(arguments).get("run_nonce").toString());
                return ToolCallResult.completed(JsonUtil.toJson(Map.of("reference", reference, "count", 42)));
            }
        };
        var result = executor.execute(tool, FunctionCall.of("id", "function", "lookup", "{}"), context);
        assertTrue(result.isCompleted());
        var candidate = result.getResult();
        assertTrue(JsonUtil.fromJson(JsonNode.class, candidate).path("reference").isIntegralNumber());
        var input = new GradingInput("Check the count", candidate, state.evidenceCollector().snapshot(),
            "Confirm the count", null, null, List.of("lookup"), null, 1, context);
        var requests = new ArrayList<String>();
        context.setDecisionProvider(request -> {
            requests.add(request.state());
            return DecisionGraderTest.decision("FAIL", 0.1);
        });
        var model = new MockLLMProvider() {
            @Override
            protected CompletionResponse doCompletion(CompletionRequest request) {
                requests.add(request.messages.getLast().getTextContent());
                return super.doCompletion(request);
            }
        };
        model.addResponse(LlmJudgeGraderTest.response(LlmJudgeGraderTest.PASS));
        context.setLlmProvider(model);
        var grader = new TieredOutcomeGrader(OutcomeRubricGuardConfig.defaults(input.rubric()));
        assertEquals(GuardStatus.SATISFIED, grader.grade(input).status());
        assertEquals(2, requests.size());
        assertTrue(input.candidateOutput().contains(NONCE));
        assertEquals(candidate, input.runToolResults().getFirst().rawResult());
        assertAll(() -> assertPrivate("Decision", requests.getFirst()), () -> assertPrivate("LLM", requests.getLast()));
    }

    private void assertPrivate(String grader, String message) {
        var data = JsonUtil.fromJson(JsonNode.class, message);
        var candidate = data.path("candidate_output").asText();
        var evidence = data.at("/tool_evidence/0/result").asText();
        assertEquals(42, JsonUtil.fromJson(JsonNode.class, candidate).path("count").asInt());
        assertEquals(42, JsonUtil.fromJson(JsonNode.class, evidence).path("count").asInt());
        assertAll(
            () -> assertFalse(candidate.contains(NONCE), grader + " candidate_output"),
            () -> assertFalse(evidence.contains(NONCE), grader + " tool_evidence"));
    }
}
