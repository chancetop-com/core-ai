package ai.core.llm;

import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author stephen
 */
class LLMProviderPostprocessTest {
    private static CompletionRequest request() {
        return CompletionRequest.of(List.of(Message.of(RoleType.USER, "hi")), List.of(), 0.0, "test-model", "test");
    }

    private static CompletionResponse toolCallResponse(FinishReason finishReason) {
        var call = FunctionCall.of("call_1", "function", "write_file", "{\"path\":\"a.txt\",\"content\":\"partial");
        var message = Message.of(RoleType.ASSISTANT, "", null, null, List.of(call));
        return CompletionResponse.of(List.of(Choice.of(finishReason, message)), new Usage(10, 20, 30));
    }

    @Test
    void preservesLengthFinishReasonWhenToolCallsAreTruncated() {
        var provider = new MockLLMProvider();
        provider.addResponse(toolCallResponse(FinishReason.LENGTH));

        var response = provider.completion(request());

        assertEquals(FinishReason.LENGTH, response.choices.getFirst().finishReason);
    }

    @Test
    void preservesContentFilterFinishReasonWhenToolCallsArePresent() {
        var provider = new MockLLMProvider();
        provider.addResponse(toolCallResponse(FinishReason.CONTENT_FILTER));

        var response = provider.completion(request());

        assertEquals(FinishReason.CONTENT_FILTER, response.choices.getFirst().finishReason);
    }

    @Test
    void normalizesStopToToolCallsWhenToolCallsArePresent() {
        var provider = new MockLLMProvider();
        provider.addResponse(toolCallResponse(FinishReason.STOP));

        var response = provider.completion(request());

        assertEquals(FinishReason.TOOL_CALLS, response.choices.getFirst().finishReason);
    }

    @Test
    void normalizesNullFinishReasonToToolCallsWhenToolCallsArePresent() {
        var provider = new MockLLMProvider();
        provider.addResponse(toolCallResponse(null));

        var response = provider.completion(request());

        assertEquals(FinishReason.TOOL_CALLS, response.choices.getFirst().finishReason);
    }
}
