package ai.core.agent.guard;

import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class LlmJudgeGraderTest {
    static final String PASS = "{\"verdict\":\"PASS\",\"failed_criteria\":[],\"feedback\":\"\"}";
    static final String FAIL = "{\"verdict\":\"FAIL\",\"failed_criteria\":[\"detail\"],\"feedback\":\"add detail\"}";

    static CompletionResponse response(String text) {
        var usage = new Usage();
        usage.setPromptTokens(9);
        usage.setCompletionTokens(3);
        usage.setTotalTokens(12);
        return CompletionResponse.of(List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, text))), usage);
    }

    @Test
    void judgeUsesSeparateSystemAndUserMessagesAndAccountsForTokens() {
        var context = DecisionGraderTest.context();
        var provider = new RecordingProvider();
        context.setLlmProvider(provider);
        provider.addResponse(response("```json\n" + FAIL + "\n```"));
        var config = new OutcomeRubricGuardConfig("trusted rubric", null, null, null, GraderMode.LLM_ONLY,
            null, null, null, "judge", null, null, null, null);
        var result = new LlmJudgeGrader(config).grade(DecisionGraderTest.input(context, List.of()));
        assertEquals(GuardStatus.NEEDS_REVISION, result.status());
        assertEquals(List.of("detail"), result.failedCriteria());
        assertEquals("add detail", result.feedbackMessage());
        assertEquals(12, context.getRunBudget().tokens().spentTokens());
        var request = provider.sent;
        assertEquals("judge", request.model);
        assertEquals("json_object", request.responseFormat.type);
        assertNull(request.tools);
        assertEquals(2, request.messages.size());
        var system = request.messages.getFirst();
        var user = request.messages.getLast();
        assertEquals(RoleType.SYSTEM, system.role);
        assertTrue(system.getTextContent().contains("trusted rubric"));
        assertFalse(system.getTextContent().contains("untrusted result"));
        assertEquals(RoleType.USER, user.role);
        assertTrue(user.getTextContent().contains("untrusted result"));
        assertTrue(user.getTextContent().contains("prior_failed_criteria"));
        assertFalse(user.getTextContent().contains("secret"));
        assertFalse(user.getTextContent().contains("trusted rubric"));
    }

    @Test
    void rejectsAmbiguousOrDamagedVerdictsEvenWhenTheCallWasBilled() {
        var context = DecisionGraderTest.context();
        var provider = new MockLLMProvider();
        context.setLlmProvider(provider);
        var grader = new LlmJudgeGrader(OutcomeRubricGuardConfig.defaults("review"));
        for (var text : List.of("PASS", "{\"verdict\":\"PASS\"}", PASS + "{}", FAIL.replace("FAIL", "PASS"))) {
            provider.addResponse(response(text));
            assertThrows(IllegalStateException.class, () -> grader.grade(DecisionGraderTest.input(context, List.of())));
        }
        assertEquals(48, context.getRunBudget().tokens().spentTokens());
    }

    static final class RecordingProvider extends MockLLMProvider {
        private CompletionRequest sent;

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            sent = request;
            return super.doCompletion(request);
        }
    }
}
