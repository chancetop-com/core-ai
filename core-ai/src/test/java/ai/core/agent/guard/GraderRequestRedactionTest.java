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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class GraderRequestRedactionTest {
    // Fake fixture value, not a credential
    private static final String SECRET = "private-ref-9713"; // gitleaks:allow
    private static final String NUMBER = "45293412478";
    private static final String ESCAPED = "private-ref-\\u0039713";

    @Test
    void duplicateKeysCannotReintroduceDiscardedPrivateValues() {
        for (var value : List.of(JsonUtil.toJson(SECRET), "\"" + ESCAPED + "\"", NUMBER)) {
            var raw = "{\"nested\":{\"ref\":" + value + ",\"ref\":\"public\"},\"count\":42}";
            requests(raw).forEach(this::assertOnlyPublicFields);
        }
    }

    private void assertOnlyPublicFields(String message) {
        var envelope = JsonUtil.fromJson(JsonNode.class, message);
        for (var path : List.of("/task_input", "/candidate_output", "/tool_evidence/0/result")) {
            var data = JsonUtil.fromJson(JsonNode.class, envelope.at(path).asText());
            assertEquals(42, data.get("count").intValue());
            assertEquals("public", data.at("/nested/ref").textValue());
        }
        assertPrivate(message);
    }

    @Test
    void embeddedEscapesAndIncompleteDocumentsStayPrivateInEveryGradingField() {
        var raw = "{\"ref\":\"" + ESCAPED + "\"}";
        for (var value : List.of(raw + " trailing", raw.substring(0, raw.length() - 1), "report " + raw, JsonUtil.toJson(Map.of("nested", raw)))) {
            for (var message : requests(value)) assertPrivate(message);
        }
    }

    private void assertPrivate(String message) {
        assertFalse(message.contains(SECRET));
        assertFalse(message.contains(NUMBER));
        assertFalse(message.contains("u0039713"));
        assertTrue(message.contains("lookup"));
    }

    private List<String> requests(String raw) {
        var messages = new ArrayList<String>();
        var context = ExecutionContext.builder().customVariable("run_nonce", SECRET).customVariable("tag", NUMBER).build();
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
        var evidence = new ToolEvidenceRecord(1, raw, "lookup", "args", raw, false);
        var input = new GradingInput(raw, raw, List.of(evidence), "check", null, null, null, List.of(raw), 2, context);
        var result = new TieredOutcomeGrader(OutcomeRubricGuardConfig.defaults("check")).grade(input);
        assertEquals(GuardStatus.SATISFIED, result.status());
        assertEquals(2, messages.size());
        assertEquals(raw, input.candidateOutput());
        assertEquals(raw, input.runToolResults().getFirst().rawResult());
        assertEquals(raw, input.priorFailedCriteria().getFirst());
        return messages;
    }
}
