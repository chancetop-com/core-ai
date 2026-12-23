package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.providers.MockLLMProvider;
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
class GradingEnvelopePrivacyTest {
    private static final String NONCE = "run-private-49610";
    private static final String TASK_SECRET = "task-private-73304";
    private static final String CALL_SECRET = "call-private-40375";
    // Fake fixture value, not a credential
    private static final String PRIOR_SECRET = "prior-private-26813"; // gitleaks:allow

    @Test
    void bothGradersMaskCopiedRuntimeValuesWithoutClippingPublicCandidateData() {
        var context = ExecutionContext.builder().customVariable("run_nonce", NONCE)
            .customVariable("request_tag", TASK_SECRET).customVariable("trace_tag", CALL_SECRET)
            .customVariable("previous_tag", PRIOR_SECRET).build();
        var messages = new ArrayList<String>();
        context.setDecisionProvider(request -> {
            messages.add(request.state());
            return DecisionGraderTest.decision("FAIL", 0.1);
        });
        var model = new MockLLMProvider() {
            @Override
            protected CompletionResponse doCompletion(CompletionRequest request) {
                messages.add(request.messages.getLast().getTextContent());
                return super.doCompletion(request);
            }
        };
        model.addResponse(LlmJudgeGraderTest.response(LlmJudgeGraderTest.PASS));
        context.setLlmProvider(model);
        var publicBody = "verified fact ".repeat(1500) + "end of answer";
        var candidate = JsonUtil.toJson(Map.of("body", publicBody, "reference", "copied " + NONCE));
        var call = new ToolEvidenceRecord(1, "id-" + CALL_SECRET, "lookup", "summary", "grounded " + NONCE, false);
        var input = new GradingInput("Check findings " + TASK_SECRET, candidate, List.of(call), "verify facts",
            null, null, List.of("lookup"), List.of("accuracy", PRIOR_SECRET), 2, context);
        var result = new TieredOutcomeGrader(OutcomeRubricGuardConfig.defaults(input.rubric())).grade(input);
        assertEquals(GuardStatus.SATISFIED, result.status());
        assertEquals(2, messages.size());
        assertEquals(candidate, input.candidateOutput());
        assertEquals("grounded " + NONCE, input.runToolResults().getFirst().rawResult());
        assertAll(
            () -> assertEnvelope("Decision", messages.getFirst(), publicBody),
            () -> assertEnvelope("LLM", messages.getLast(), publicBody),
            () -> assertFalse(messages.getLast().contains(PRIOR_SECRET), "LLM prior_failed_criteria"));
    }

    private void assertEnvelope(String label, String message, String publicBody) {
        var envelope = JsonUtil.fromJson(JsonNode.class, message);
        var candidate = JsonUtil.fromJson(JsonNode.class, envelope.path("candidate_output").asText());
        assertEquals(publicBody, candidate.path("body").asText());
        assertTrue(envelope.path("task_input").asText().contains("Check findings"));
        assertEquals("lookup", envelope.at("/tools_called/0").asText());
        assertTrue(envelope.at("/tool_evidence/0/result").asText().contains("grounded"));
        assertAll(
            () -> assertFalse(envelope.at("/tool_evidence/0/result").asText().contains(NONCE), label + " tool result"),
            () -> assertFalse(candidate.toString().contains(NONCE), label + " candidate_output"),
            () -> assertFalse(message.contains(TASK_SECRET), label + " task_input"),
            () -> assertFalse(message.contains(CALL_SECRET), label + " tool_call_id"));
    }
}
