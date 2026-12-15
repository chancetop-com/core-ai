package ai.core.server.evaluation.service;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.AssistantMessage;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentSandboxConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.ToolRef;
import ai.core.server.evaluation.domain.CandidateSnapshotEntity;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvaluationEntity;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.server.run.AgentTranscriptBuilder;
import ai.core.server.tool.ToolRegistryService;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolRegistryFactory;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class EvalMockToolsTest {
    @Test
    void agentExecutesMockToolsWithoutInvokingRealToolAndRecordsMockedTrajectory() {
        var realToolInvocations = new AtomicInteger(0);
        var realTool = new SpyToolCall("get_weather", realToolInvocations);

        var declared = new EvalBodies.DeclaredTool();
        declared.name = realTool.getName();
        declared.description = realTool.getDescription();
        declared.source = "BUILTIN";
        declared.parametersSchemaJson = "{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\"}}}";

        var matchedRule = new EvalBodies.MockToolRule();
        matchedRule.toolName = "get_weather";
        matchedRule.argMatchMode = "SUBSET";
        matchedRule.argsJson = "{\"city\":\"Seattle\"}";
        matchedRule.response = "{\"temp\":15,\"condition\":\"rain\"}";

        var config = new EvalMockToolProvider.RuntimeConfig();
        config.declaredTools = List.of(declared);
        config.mockResponses = List.of(matchedRule);
        config.strictMock = Boolean.TRUE;

        var registry = EvalMockToolProvider.createIsolatedRegistry(JsonUtil.toJson(config));
        var context = ExecutionContext.builder().build();
        var llm = new ScriptedToolLLMProvider();
        var agent = Agent.builder()
            .name("weather-agent")
            .llmProvider(llm)
            .model("mock-model")
            .systemPrompt("Use get_weather tool.")
            .toolRegistry(registry)
            .executionContext(context)
            .maxTurn(5)
            .build();
        agent.setAuthenticated(true);

        var output = agent.run("What is the weather in Seattle and Mars?");
        assertEquals("Seattle is 15C rain; Mars lookup failed as expected.", output);
        assertEquals(0, realToolInvocations.get());

        var transcript = AgentTranscriptBuilder.fromAgent(agent);
        var agentRun = new AgentRun();
        agentRun.traceId = "trace-mock-1";
        agentRun.transcript = transcript;
        var trajectory = EvalTrajectoryExtractor.fromAgentRun(agentRun);

        assertEquals(2, trajectory.toolCalls.size());
        assertEquals("get_weather", trajectory.toolCalls.get(0).toolName);
        assertEquals("MOCKED", trajectory.toolCalls.get(0).status);
        assertTrue(trajectory.toolCalls.get(0).result.contains("15"));
        assertEquals("get_weather", trajectory.toolCalls.get(1).toolName);
        assertEquals("MOCKED", trajectory.toolCalls.get(1).status);
        assertTrue(trajectory.toolCalls.get(1).result.contains("strictMock"));
    }

    @Test
    void mockToolProviderSupportsExactRegexAndErrorRules() {
        var declared = new EvalBodies.DeclaredTool();
        declared.name = "search";
        declared.description = "search docs";

        var exactRule = new EvalBodies.MockToolRule();
        exactRule.toolName = "search";
        exactRule.argMatchMode = "EXACT";
        exactRule.argsJson = "{\"q\":\"alpha\"}";
        exactRule.response = "exact-hit";

        var regexRule = new EvalBodies.MockToolRule();
        regexRule.toolName = "search";
        regexRule.argMatchMode = "REGEX";
        regexRule.argsPattern = "forbidden";
        regexRule.error = "simulated 403 error";

        var config = new EvalMockToolProvider.RuntimeConfig();
        config.declaredTools = List.of(declared);
        config.mockResponses = List.of(exactRule, regexRule);
        config.strictMock = Boolean.TRUE;

        var provider = new EvalMockToolProvider(config);
        var tool = provider.provide().get("search");
        assertNotNull(tool);

        var exactHit = tool.execute("{\"q\":\"alpha\"}", ExecutionContext.builder().build());
        assertEquals("exact-hit", exactHit.getResult());

        var regexError = tool.execute("{\"q\":\"forbidden-doc\"}", ExecutionContext.builder().build());
        assertTrue(regexError.isFailed());
        assertTrue(regexError.getResult().contains("simulated 403 error"));

        var strictMiss = tool.execute("{\"q\":\"alpha\",\"extra\":true}", ExecutionContext.builder().build());
        assertTrue(strictMiss.isFailed());
        assertTrue(strictMiss.getResult().contains("strictMock"));
    }

    @Test
    void snapshotBuilderFreezesDeclaredToolsForMockToolsAndRejectsUnsafeCapabilities() {
        var builder = new EvalSnapshotBuilder();
        builder.agentDefinitionStore = mock(AgentDefinitionStore.class);
        builder.permissionService = mock(PermissionService.class);
        builder.evaluationStore = mock(EvaluationStore.class);
        builder.toolRegistryService = mock(ToolRegistryService.class);

        var spyCount = new AtomicInteger(0);
        var spyTool = new SpyToolCall("lookup_order", spyCount);
        var resolvedRegistry = ToolRegistryFactory.createEmpty();
        resolvedRegistry.registerProvider(ListToolProvider.of("test", List.of(spyTool)));
        when(builder.toolRegistryService.resolveToToolRegistry(any(), any(), any())).thenReturn(resolvedRegistry);
        when(builder.evaluationStore.listSnapshots(any())).thenReturn(List.of());

        var definition = publishedAgentWithTool();
        when(builder.agentDefinitionStore.get("agent-1")).thenReturn(Optional.of(definition));

        var evaluation = new EvaluationEntity();
        evaluation.id = "eval-1";
        evaluation.agentId = "agent-1";

        assertThrows(EvalValidationException.class,
            () -> builder.build(evaluation, EvalEnums.Source.PUBLISHED, EvalEnums.Profile.OFFLINE_TEXT, "owner"));

        CandidateSnapshotEntity snapshot = builder.build(
            evaluation, EvalEnums.Source.PUBLISHED, EvalEnums.Profile.MOCK_TOOLS, "owner");
        var body = JsonUtil.fromJson(EvalBodies.CandidateSnapshotBody.class, snapshot.snapshotJson);
        assertNotNull(body.declaredTools);
        assertEquals(1, body.declaredTools.size());
        assertEquals("lookup_order", body.declaredTools.get(0).name);
        assertFalse(body.declaredTools.get(0).schemaHash.isBlank());
        assertEquals(0, spyCount.get());

        definition.publishedConfig.sandboxConfig = new AgentSandboxConfig();
        assertThrows(EvalValidationException.class,
            () -> builder.build(evaluation, EvalEnums.Source.PUBLISHED, EvalEnums.Profile.MOCK_TOOLS, "owner"));
    }

    private AgentDefinition publishedAgentWithTool() {
        var definition = new AgentDefinition();
        definition.id = "agent-1";
        definition.userId = "owner";
        definition.name = "Order Bot";
        definition.type = DefinitionType.AGENT;
        definition.status = AgentStatus.PUBLISHED;
        definition.updatedAt = ZonedDateTime.now();
        var config = new AgentPublishedConfig();
        config.systemPrompt = "Help with orders";
        config.model = "gpt-5-mini";
        var toolRef = new ToolRef();
        toolRef.id = "tool-1";
        config.tools = List.of(toolRef);
        definition.publishedConfig = config;
        return definition;
    }

    private static final class SpyToolCall extends ToolCall {
        private final AtomicInteger counter;

        private SpyToolCall(String name, AtomicInteger counter) {
            setName(name);
            setDescription("Real tool that must never execute in MOCK_TOOLS");
            setParameters(List.of());
            this.counter = counter;
        }

        @Override
        public ToolCallResult execute(String arguments) {
            counter.incrementAndGet();
            return ToolCallResult.completed("REAL_SIDE_EFFECT");
        }
    }

    private static final class ScriptedToolLLMProvider extends LLMProvider {
        private int turn;

        private ScriptedToolLLMProvider() {
            super(new LLMProviderConfig("mock-model", 0.0, null));
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            turn++;
            if (turn == 1) {
                var call1 = FunctionCall.of("call-1", "function", "get_weather", "{\"city\":\"Seattle\"}");
                var call2 = FunctionCall.of("call-2", "function", "get_weather", "{\"city\":\"Mars\"}");
                var msg = new AssistantMessage();
                msg.role = RoleType.ASSISTANT;
                msg.content = "";
                msg.toolCalls = List.of(call1, call2);
                var choice = Choice.of(FinishReason.TOOL_CALLS, msg.toMessage());
                return CompletionResponse.of(List.of(choice), new Usage(20, 10, 30));
            }
            var msg = new AssistantMessage();
            msg.role = RoleType.ASSISTANT;
            msg.content = "Seattle is 15C rain; Mars lookup failed as expected.";
            var choice = Choice.of(FinishReason.STOP, msg.toMessage());
            return CompletionResponse.of(List.of(choice), new Usage(40, 15, 55));
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            return doCompletion(request);
        }

        @Override
        public EmbeddingResponse embeddings(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CaptionImageResponse captionImage(CaptionImageRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String name() {
            return "scripted-mock";
        }
    }
}
