package ai.core.agent;

import ai.core.agent.guard.RunHarnessState;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.ResponseFormat;
import ai.core.llm.domain.RoleType;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.llm.streaming.StreamingCallback;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class ModelGatewayResponseFormatFallbackTest {
    @Test
    void nullableProviderTemperatureCanBeResolvedByTheGateway() {
        var llm = new MockLLMProvider(new LLMProviderConfig("gateway-model", null, null));
        llm.addResponse(AgentStructuredOutputTest.text(AgentStructuredOutputTest.FINAL));
        var agent = agent(llm);
        assertNull(ModelGateway.resolveTemperature(agent));
        assertEquals(AgentStructuredOutputTest.FINAL, agent.run("test"));
    }

    @Test
    void nativeFormatIsForwardedWithToolsAndStrictMode() {
        var provider = new RejectingProvider(null, false);
        provider.addResponse(AgentStructuredOutputTest.text(AgentStructuredOutputTest.FINAL));
        var agent = agent(provider);
        assertEquals(AgentStructuredOutputTest.FINAL, agent.run("query"));
        assertEquals(1, provider.requests.size());
        assertFalse(provider.requests.getFirst().tools.isEmpty());
        var format = provider.requests.getFirst().responseFormat;
        assertEquals("json_schema", format.type);
        assertTrue(format.jsonSchema.strict);
        assertFalse(RunHarnessState.of(agent.getExecutionContext()).nativeResponseFormatDegraded());
    }

    @Test
    void downgradesOnlyForThisRunAndKeepsThePromptOutOfHistory() {
        for (var error : List.of("HTTP 422: tools and response_format are not supported together", "statusCode=400: unsupported json_object",
            "HTTP 400: tools and text.format are not supported together", "HTTP 422: response_format cannot be combined with tools",
            "status_code=422: tools and text.format are mutually exclusive", "HTTP 400: cannot use tools with json_schema")) {
            var provider = new RejectingProvider(error, false);
            provider.addResponses(AgentStructuredOutputTest.text("invalid"),
                AgentStructuredOutputTest.text("```json\n { \"value\" : 2 }\n```"), AgentStructuredOutputTest.text(AgentStructuredOutputTest.FINAL));
            var agent = agent(provider);
            assertEquals(AgentStructuredOutputTest.FINAL, agent.run("query"));
            var state = RunHarnessState.of(agent.getExecutionContext());
            assertTrue(state.nativeResponseFormatDegraded());
            assertTrue(state.outcomeGuardResult().nativeResponseFormatDegraded());
            assertEquals(3, provider.requests.size());
            assertNotNull(provider.requests.getFirst().responseFormat);
            for (int i = 1; i <= 2; i++) {
                var request = provider.requests.get(i);
                assertNull(request.responseFormat);
                assertEquals(RoleType.SYSTEM, request.messages.getFirst().role);
                assertTrue(request.messages.getFirst().getJoinedTextContent().contains("required"));
            }
            assertEquals("system", agent.getMessages().getFirst().getJoinedTextContent());
            assertEquals(AgentStructuredOutputTest.FINAL, agent.run("again"));
            assertNotNull(provider.requests.getLast().responseFormat);
            assertFalse(RunHarnessState.of(agent.getExecutionContext()).nativeResponseFormatDegraded());
        }
    }

    @Test
    void rejectsMalformedSchemasTransportErrorsAndPartialStreamsWithoutRetry() {
        for (var error : List.of("statusCode=400: invalid schema for response_format: unsupported keyword",
                "HTTP 500: unsupported response_format", "HTTP 422: request too large", "unsupported response_format",
                "HTTP 400: invalid schema for text.format: unsupported keyword", "HTTP 422: unsupported keyword in text.format.schema",
                "HTTP 400: unsupported context.format", "HTTP 401: text.format not supported", "HTTP 500: text.format cannot be combined with tools")) {
            var provider = new RejectingProvider(error, false);
            assertThrows(RuntimeException.class, () -> agent(provider).run("test"));
            assertEquals(1, provider.requests.size());
        }
        var partial = new RejectingProvider("HTTP 400: unsupported response_format", true);
        var agent = Agent.builder().llmProvider(partial).compression(false).responseFormat(ResponseFormat.jsonObject()).build();
        assertThrows(RuntimeException.class, () -> agent.run("test"));
        assertEquals(1, partial.requests.size());
    }

    private Agent agent(MockLLMProvider provider) {
        return Agent.builder().llmProvider(provider).systemPrompt("system").compression(false)
            .toolCalls(List.of(AgentStructuredOutputTest.lookup())).responseSchema(AgentStructuredOutputTest.SCHEMA, true).build();
    }

    private static final class RejectingProvider extends MockLLMProvider {
        private final List<CompletionRequest> requests = new ArrayList<>();
        private final String rejection;
        private final boolean partial;

        RejectingProvider(String rejection, boolean partial) {
            this.rejection = rejection;
            this.partial = partial;
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            requests.add(request);
            if (rejection != null && requests.size() == 1) {
                if (partial) callback.onChunk("partial");
                throw new IllegalArgumentException(rejection);
            }
            return doCompletion(request);
        }
    }
}
