package ai.core.server.gateway;

import ai.core.agent.Agent;
import ai.core.agent.guard.RunHarnessState;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.LLMStreamException;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.server.run.ResponseSchemaConverter;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class GatewayResponseFormatToolsFallbackTest {
    private static final String SCHEMA = "{\"type\":\"object\",\"required\":[\"value\"]}";
    private static final String MODEL = "test-harness-model";

    private static ToolCall tool() {
        return new ToolCall("lookup", "lookup", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                return ToolCallResult.completed("ok");
            }
        };
    }

    private static GatewayLLMProvider gateway(Upstream upstream) {
        var provider = new GatewayProviderConfig();
        provider.id = "unit";
        provider.name = provider.id;
        provider.enabled = Boolean.TRUE;
        provider.type = "litellm";
        provider.baseUrl = "https://unit.invalid";
        provider.updatedAt = ZonedDateTime.now();
        var protector = new GatewaySecretProtector("unit");
        provider.apiKeyEncrypted = protector.protect("test");
        var model = new GatewayModelConfig();
        model.id = MODEL;
        model.modelId = MODEL;
        model.upstreamModel = "upstream";
        model.enabled = Boolean.TRUE;
        model.providerId = provider.id;
        model.endpointTypes = List.of("chat.completions");
        model.priority = 100L;
        var routing = new GatewayRoutingEngine();
        routing.providerStore = GatewayStoreTestSupport.providerStore(List.of(provider));
        routing.modelStore = GatewayStoreTestSupport.modelStore(List.of(model));
        return new GatewayLLMProvider(new LLMProviderConfig(MODEL, null, null), routing, protector, null) {
            @Override
            LiteLLMProvider createUpstreamProvider(GatewayProviderConfig config, String upstreamModel, String endpoint) {
                return upstream;
            }
        };
    }

    @AfterEach
    void clear() {
        ResponseFormatRuntimeOverrides.clear();
    }

    @Test
    void agentDropsFormatOnlyAfterBothNativeModesFailAndDoesNotPoisonModelCache() {
        var upstream = new Upstream();
        var gateway = gateway(upstream);
        var agent = Agent.builder().llmProvider(gateway).model(MODEL).systemPrompt("system").toolCalls(List.of(tool()))
            .compression(false).responseSchema(SCHEMA, true).build();
        assertEquals("{\"value\":42}", agent.run("task"));
        assertEquals(List.of("json_schema", "json_object", "prompt"), upstream.formats);
        assertTrue(upstream.systems.get(1).contains("required"));
        assertEquals(1, upstream.systems.get(2).split("required", -1).length - 1);
        assertTrue(RunHarnessState.of(agent.getExecutionContext()).outcomeGuardResult().nativeResponseFormatDegraded());
        assertEquals("system", agent.getMessages().getFirst().getJoinedTextContent());
        assertFalse(ResponseFormatRuntimeOverrides.isJsonModeOnly(MODEL));
        var next = CompletionRequest.of(List.of(Message.of(RoleType.USER, "query")), null, 0.0, MODEL, "no-tools");
        next.responseFormat = ResponseSchemaConverter.fromJsonSchema(SCHEMA);
        gateway.completion(next);
        assertEquals("json_schema", upstream.formats.getLast());
    }

    @Test
    void bothNativeLevelsRecognizeTheWireFieldsAndKeepTheCacheIsolated() {
        var upstream = new Upstream();
        upstream.rejection = "tools and text.format are not supported together";
        var agent = Agent.builder().llmProvider(gateway(upstream)).model(MODEL).systemPrompt("system").toolCalls(List.of(tool()))
            .compression(false).responseSchema(SCHEMA, true).build();
        assertEquals("{\"value\":42}", agent.run("task"));
        assertEquals(List.of("json_schema", "json_object", "prompt"), upstream.formats);
        assertFalse(ResponseFormatRuntimeOverrides.isJsonModeOnly(MODEL));
        assertTrue(JsonSchemaRejection.matches(new LLMStreamException("statusCode=400 response_format cannot be combined with tools")));
        assertFalse(JsonSchemaRejection.matches(new LLMStreamException("statusCode=400 invalid schema for text.format: unsupported keyword")));
        assertFalse(JsonSchemaRejection.matches(new LLMStreamException("statusCode=500 text.format not supported")));
    }

    @Test
    void originalRequestSurvivesRejectedCombination() {
        var request = CompletionRequest.of(List.of(Message.of(RoleType.SYSTEM, "original"), Message.of(RoleType.USER, "input")),
            List.of(tool().toTool()), null, MODEL, "check");
        request.responseFormat = ResponseSchemaConverter.fromJsonSchema(SCHEMA, true);
        var gateway = gateway(new Upstream());
        assertThrows(LLMStreamException.class, () -> gateway.completion(request));
        assertEquals("json_schema", request.responseFormat.type);
        assertEquals("original", request.messages.getFirst().getJoinedTextContent());
        assertFalse(ResponseFormatRuntimeOverrides.isJsonModeOnly(MODEL));
    }

    private static final class Upstream extends LiteLLMProvider {
        private final List<String> formats = new ArrayList<>();
        private final List<String> systems = new ArrayList<>();
        private String rejection;

        Upstream() {
            super(new LLMProviderConfig(null, null, null), "https://unit.invalid", "test");
        }

        @Override
        public CompletionResponse delegateCompletionStream(CompletionRequest request, StreamingCallback callback) {
            formats.add(request.responseFormat == null ? "prompt" : request.responseFormat.type);
            systems.add(request.messages.getFirst().getJoinedTextContent());
            if (request.responseFormat != null && request.tools != null && !request.tools.isEmpty()) {
                if (rejection != null) throw new LLMStreamException("statusCode=422 " + rejection);
                if ("json_schema".equals(request.responseFormat.type)) {
                    throw new LLMStreamException("statusCode=400 response_format not supported with tools");
                }
                throw new LLMStreamException("statusCode=422 json_object not supported with tools");
            }
            var message = Message.of(RoleType.ASSISTANT, "```json\n { \"value\" : 42 }\n```");
            return CompletionResponse.of(List.of(Choice.of(FinishReason.STOP, message)), new Usage(7, 2, 9));
        }
    }
}
