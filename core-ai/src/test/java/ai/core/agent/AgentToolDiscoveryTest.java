package ai.core.agent;

import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Tool;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.mcp.client.McpClientManager;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.mcp.McpToolProvider;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolExposure;
import ai.core.tool.registry.ToolProvider;
import ai.core.tool.registry.ToolRegistryFactory;
import ai.core.tool.tools.ToolActivationTool;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests unified ToolRegistry deferred tool discovery wired by {@link AgentAssembler}.
 *
 * @author stephen
 */
class AgentToolDiscoveryTest {

    private static ToolCall stubTool(String name, String description, boolean discoverable, ToolExposure exposure) {
        return new StubTool(name, description, discoverable, exposure);
    }

    private static String findToolDescription(List<Tool> tools, String name) {
        return tools.stream()
                .filter(t -> t.function != null && name.equals(t.function.name))
                .map(t -> t.function.description)
                .findFirst()
                .orElse(null);
    }

    @Test
    void toolRegistryDeferredToolsShouldWireActivationToolAndBecomeDirectOnActivate() {
        var directTool = stubTool("read_file", "Read local files", false, ToolExposure.DIRECT);
        var deferredTool = stubTool("sql_query", "Execute SQL queries", false, ToolExposure.DEFERRED);
        var registry = ToolRegistryFactory.createEmpty();
        registry.registerProvider(new CustomToolProvider("custom", Map.of(
                directTool.getName(), directTool,
                deferredTool.getName(), deferredTool)));

        var agent = Agent.builder()
                .name("deferred-registry-agent")
                .systemPrompt("test")
                .llmProvider(new MockLLMProvider())
                .toolRegistry(registry)
                .build();

        assertEquals(ToolExposure.DEFERRED, deferredTool.getExposure());
        assertFalse(deferredTool.isLlmVisible());
        assertEquals(ToolExposure.DIRECT, directTool.getExposure());
        assertTrue(directTool.isLlmVisible());

        var initialMat = agent.toolRegistry.materialize();
        var initialNames = initialMat.definitions().stream().map(t -> t.function.name).toList();
        assertTrue(initialNames.contains("read_file"));
        assertTrue(initialNames.contains(ToolActivationTool.TOOL_NAME));
        assertFalse(initialNames.contains("sql_query"));

        var activationTool = initialMat.getDispatchMap().get(ToolActivationTool.TOOL_NAME);
        assertNotNull(activationTool);
        var descBefore = activationTool.getDescription();
        assertTrue(descBefore.contains("sql_query"));
        assertFalse(descBefore.contains("read_file"));

        var activateResult = activationTool.execute("{\"tool_names\": [\"sql_query\"]}");
        assertTrue(activateResult.isCompleted());
        assertTrue(activateResult.getResult().contains("Activated tools: sql_query"));
        assertEquals(ToolExposure.DIRECT, deferredTool.getExposure());
        assertTrue(deferredTool.isLlmVisible());
        assertEquals(descBefore, activationTool.getDescription());

        var afterMat = agent.toolRegistry.materialize();
        var afterNames = afterMat.definitions().stream().map(t -> t.function.name).toList();
        assertTrue(afterNames.contains("read_file"));
        assertTrue(afterNames.contains(ToolActivationTool.TOOL_NAME));
        assertTrue(afterNames.contains("sql_query"));
    }

    @Test
    void mcpToolProviderDeferredToolsShouldWireActivationToolAndSearchByServerLabel() {
        var manager = mock(McpClientManager.class);
        when(manager.hasServer("srv-stripe-01")).thenReturn(Boolean.TRUE);
        when(manager.isSnapshotMode()).thenReturn(Boolean.TRUE);
        when(manager.toolSnapshot("srv-stripe-01")).thenReturn(Optional.of(List.of(
                McpSchema.Tool.builder().name("list_charges").description("List recent payment charges").build(),
                McpSchema.Tool.builder().name("create_refund").description("Refund a payment").build())));

        var registry = ToolRegistryFactory.createEmpty();
        registry.registerProvider(new DeferredMcpToolProvider("srv-stripe-01", "stripe", manager));

        var agent = Agent.builder()
                .name("mcp-deferred-agent")
                .systemPrompt("test")
                .llmProvider(new MockLLMProvider())
                .toolRegistry(registry)
                .build();

        var initialMat = agent.toolRegistry.materialize();
        var initialNames = initialMat.definitions().stream().map(t -> t.function.name).toList();
        assertEquals(List.of(ToolActivationTool.TOOL_NAME), initialNames);

        var activationTool = initialMat.getDispatchMap().get(ToolActivationTool.TOOL_NAME);
        assertNotNull(activationTool);
        var descBefore = activationTool.getDescription();

        var searchResult = activationTool.execute("{\"query\": \"stripe\"}");
        assertTrue(searchResult.isCompleted());
        assertTrue(searchResult.getResult().contains("list_charges"));
        assertTrue(searchResult.getResult().contains("create_refund"));

        var activateResult = activationTool.execute("{\"tool_names\": [\"list_charges\"]}");
        assertTrue(activateResult.isCompleted());
        assertEquals(descBefore, activationTool.getDescription());

        var afterMat = agent.toolRegistry.materialize();
        var afterNames = afterMat.definitions().stream().map(t -> t.function.name).toList();
        assertTrue(afterNames.contains("list_charges"));
        assertFalse(afterNames.contains("create_refund"));
    }

    @Test
    void derivedRegistryWithToolNamesShouldWireActivationToolForDeferredTools() {
        var directTool = stubTool("direct_tool", "Direct tool", false, ToolExposure.DIRECT);
        var deferredTool = stubTool("deferred_tool", "Deferred tool", true, null);
        var sourceRegistry = ToolRegistryFactory.createEmpty();
        sourceRegistry.registerProvider(ListToolProvider.of("source", List.of(directTool, deferredTool)));

        var agent = Agent.builder()
                .name("derived-deferred-agent")
                .systemPrompt("test")
                .llmProvider(new MockLLMProvider())
                .toolRegistry(sourceRegistry)
                .toolNames(List.of("direct_tool", "deferred_tool"))
                .build();

        var initialNames = agent.toolRegistry.materialize().definitions().stream()
                .map(t -> t.function.name)
                .toList();
        assertTrue(initialNames.contains("direct_tool"));
        assertTrue(initialNames.contains(ToolActivationTool.TOOL_NAME));
        assertFalse(initialNames.contains("deferred_tool"));
        assertFalse(sourceRegistry.providers().containsKey(ToolActivationTool.TOOL_NAME));
    }

    @Test
    void endToEndAgentRunShouldActivateDeferredToolAndPreserveStaticActivationDescription() {
        var directTool = stubTool("read_file", "Read files", false, ToolExposure.DIRECT);
        var deferredTool = stubTool("warehouse_query", "Run warehouse SQL", false, ToolExposure.DEFERRED);
        var registry = ToolRegistryFactory.createEmpty();
        registry.registerProvider(ListToolProvider.of("tools", List.of(directTool, deferredTool)));

        var provider = new MockLLMProvider();
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.TOOL_CALLS, Message.of(
                        RoleType.ASSISTANT, "", null, null,
                        List.of(FunctionCall.of("call_1", "function", ToolActivationTool.TOOL_NAME,
                                "{\"tool_names\": [\"warehouse_query\"]}"))))),
                null));
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.TOOL_CALLS, Message.of(
                        RoleType.ASSISTANT, "", null, null,
                        List.of(FunctionCall.of("call_2", "function", "warehouse_query", "{}"))))),
                null));
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "Query finished"))),
                null));

        var capturedRequests = new ArrayList<CompletionRequest>();
        var agent = Agent.builder()
                .name("e2e-deferred-agent")
                .systemPrompt("test")
                .llmProvider(provider)
                .toolRegistry(registry)
                .compression(false)
                .addAgentLifecycle(new AbstractLifecycle() {
                    @Override
                    public void beforeModel(CompletionRequest request, ExecutionContext context) {
                        capturedRequests.add(request);
                    }
                })
                .build();

        var output = agent.run("run warehouse query", ExecutionContext.empty());
        assertEquals("Query finished", output);
        assertEquals(3, capturedRequests.size());

        var turn1Names = capturedRequests.get(0).tools.stream().map(t -> t.function.name).toList();
        var turn2Names = capturedRequests.get(1).tools.stream().map(t -> t.function.name).toList();
        assertFalse(turn1Names.contains("warehouse_query"));
        assertTrue(turn1Names.contains(ToolActivationTool.TOOL_NAME));
        assertTrue(turn2Names.contains("warehouse_query"));
        assertTrue(turn2Names.contains(ToolActivationTool.TOOL_NAME));

        var turn1ActivationDesc = findToolDescription(capturedRequests.get(0).tools, ToolActivationTool.TOOL_NAME);
        var turn2ActivationDesc = findToolDescription(capturedRequests.get(1).tools, ToolActivationTool.TOOL_NAME);
        assertNotNull(turn1ActivationDesc);
        assertEquals(turn1ActivationDesc, turn2ActivationDesc);
    }

    @Test
    void directOnlyRegistryShouldNotWireActivationTool() {
        var directTool = stubTool("read_file", "Read files", false, ToolExposure.DIRECT);
        var hiddenTool = stubTool("internal_hook", "Internal hook", false, ToolExposure.HIDDEN);
        var registry = ToolRegistryFactory.createEmpty();
        registry.registerProvider(ListToolProvider.of("tools", List.of(directTool, hiddenTool)));

        var agent = Agent.builder()
                .name("direct-only-agent")
                .systemPrompt("test")
                .llmProvider(new MockLLMProvider())
                .toolRegistry(registry)
                .build();

        var allNames = agent.getToolCalls().stream().map(ToolCall::getName).toList();
        assertFalse(allNames.contains(ToolActivationTool.TOOL_NAME));
    }

    @Test
    void existingActivationToolShouldNotBeDuplicated() {
        var deferredTool = stubTool("sql_query", "Execute SQL queries", false, ToolExposure.DEFERRED);
        var registry = ToolRegistryFactory.createEmpty();
        registry.registerProvider(ListToolProvider.of("db", List.of(deferredTool)));
        var existingActivation = ToolActivationTool.builder().toolRegistry(registry).build();
        registry.registerProvider(ListToolProvider.of("custom-activation", List.of(existingActivation)));

        var agent = Agent.builder()
                .name("existing-activation-agent")
                .systemPrompt("test")
                .llmProvider(new MockLLMProvider())
                .toolRegistry(registry)
                .build();

        var activationCount = agent.getToolCalls().stream()
                .filter(t -> ToolActivationTool.TOOL_NAME.equals(t.getName()))
                .count();
        assertEquals(1, activationCount);
        assertFalse(agent.toolRegistry.providers().containsKey(ToolActivationTool.TOOL_NAME));
    }

    private static final class StubTool extends ToolCall {
        StubTool(String name, String description, boolean discoverable, ToolExposure exposure) {
            setName(name);
            setDescription(description);
            setParameters(List.of());
            setDiscoverable(discoverable);
            if (exposure != null) {
                setExposure(exposure);
            }
        }

        @Override
        public ToolCallResult execute(String arguments) {
            return ToolCallResult.completed("executed " + getName());
        }
    }

    private static final class CustomToolProvider implements ToolProvider {
        private final String id;
        private final Map<String, ToolCall> tools;

        CustomToolProvider(String id, Map<String, ToolCall> tools) {
            this.id = id;
            this.tools = new LinkedHashMap<>(tools);
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public Map<String, ToolCall> provide() {
            return tools;
        }
    }

    private static final class DeferredMcpToolProvider extends McpToolProvider {
        DeferredMcpToolProvider(String lookupKey, String serverName, McpClientManager manager) {
            super(lookupKey, serverName, manager, null, RefreshPolicy.ONCE);
        }

        @Override
        public Map<String, ToolCall> provide() {
            var provided = super.provide();
            for (var tool : provided.values()) {
                tool.setExposure(ToolExposure.DEFERRED);
            }
            return provided;
        }
    }
}
