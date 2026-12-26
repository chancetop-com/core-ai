package ai.core.tool.registry;

import ai.core.agent.ExecutionContext;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameter;
import ai.core.tool.ToolCallParameterType;
import ai.core.tool.ToolCallResult;
import ai.core.utils.Platform;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class ToolRegistryTest {

    // -- helpers --

    static ToolProvider createProvider(String id, int priority, Map<String, ToolCall> tools) {
        return new SimpleToolProvider(id, priority, tools);
    }

    static ToolCall newEchoTool(String name, String description, ToolExposure exposure) {
        var tool = new EchoTool(name, description);
        if (exposure != null) {
            tool.setExposure(exposure);
        }
        return tool;
    }

    private ToolRegistry registry;
    private ExecutionContext ctx;

    @BeforeEach
    void setUp() {
        registry = new ToolRegistry();
        ctx = ExecutionContext.builder()
                .customVariable("workspace", "/tmp/test")
                .build();
    }

    @Test
    void latestToolsDoNotAskTheProvidersAgain() {
        var asked = new AtomicInteger();
        registry.registerProvider(new SimpleToolProvider("remote", 1, Map.of()) {
            @Override
            public Map<String, ToolCall> provide() {
                return Map.of("tool_" + asked.incrementAndGet(), new EchoTool("tool_" + asked.get(), "remote tool"));
            }
        });
        assertEquals("tool_1", registry.latestToolCalls().getFirst().getName(), "nothing was handed out before, so it has to ask");
        assertEquals("tool_1", registry.latestToolCalls().getFirst().getName());
        registry.materialize();
        assertEquals("tool_2", registry.latestToolCalls().getFirst().getName());
        assertEquals(2, asked.get());
    }

    @Test
    void shouldResolveToolByName() {
        var tool = new EchoTool("test_echo", "test tool");
        registry.registerProvider(ListToolProvider.of(List.of(tool)));

        var resolved = registry.materialize().getDispatchMap().get("test_echo");
        assertNotNull(resolved);
        assertEquals("test_echo", resolved.getName());
    }

    @Test
    void shouldReturnNullForUnknownName() {
        registry.registerProvider(ListToolProvider.of(List.of()));

        var resolved = registry.materialize().getDispatchMap().get("nonexistent");
        assertNull(resolved);
    }

    @Test
    void onceNonEmptyRetriesWhileEmptyAndCachesTheFirstToolSet() {
        var calls = new AtomicInteger();
        registry.registerProvider(new LateServerProvider(calls));

        assertTrue(registry.materialize().getDispatchMap().isEmpty());
        assertTrue(registry.materialize().getDispatchMap().containsKey("late_tool"));
        assertTrue(registry.materialize().getDispatchMap().containsKey("late_tool"));
        assertEquals(2, calls.get());
    }

    @Nested
    class BuiltinProvider {
        @Test
        void shouldProvideBuiltinTools() {
            var provider = BuiltinToolProvider.fromSet("builtin-all");
            assertEquals(ToolProvider.BUILTIN_ALL, provider.id());
            assertEquals(10, provider.priority());
        }

        @Test
        void shouldRegisterAndMaterializeBuiltinTools() {
            registry.registerProvider(BuiltinToolProvider.fromSet("builtin-all"));

            var mat = registry.materialize();
            var names = mat.definitions().stream().map(t -> t.function.name).toList();

            assertTrue(names.contains("read_file"));
            assertTrue(names.contains("write_file"));
        }

        @Test
        void shouldApplyEnhancerOnceForStaticProvider() {
            var applied = new AtomicInteger();
            registry.registerProvider(BuiltinToolProvider.fromSet(ToolProvider.BUILTIN_MEDIA_GENERATION, null, null, null,
                    tools -> enhance(tools, applied)));

            assertEquals("generation 1", description(registry, "generate_image"));
            assertEquals("generation 1", description(registry, "generate_image"));
            assertEquals(1, applied.get());
        }

        @Test
        void shouldReapplyEnhancerOnEveryMaterializeForRefreshingProvider() {
            var applied = new AtomicInteger();
            registry.registerProvider(BuiltinToolProvider.refreshing(ToolProvider.BUILTIN_MEDIA_GENERATION, null, null, null,
                    tools -> enhance(tools, applied)));

            assertEquals("generation 1", description(registry, "generate_image"));
            assertEquals("generation 2", description(registry, "generate_image"));
            assertEquals(2, applied.get());
        }

        private List<ToolCall> enhance(List<ToolCall> tools, AtomicInteger applied) {
            var generation = applied.incrementAndGet();
            return tools.stream()
                    .map(tool -> newEchoTool(tool.getName(), "generation " + generation, ToolExposure.DIRECT))
                    .toList();
        }

        private String description(ToolRegistry registry, String toolName) {
            return registry.materialize().getDispatchMap().get(toolName).getDescription();
        }
    }

    @Nested
    class Registration {
        @Test
        void shouldResolveNameConflictByPriority() {
            registry.registerProvider(createProvider("high", 5,
                    Map.of("shared", newEchoTool("shared", "high prio", ToolExposure.DIRECT))));
            registry.registerProvider(createProvider("low", 100,
                    Map.of("shared", newEchoTool("shared", "low prio", ToolExposure.DIRECT))));

            var mat = registry.materialize();
            assertEquals(1, mat.definitions().size());
            assertEquals("high prio", mat.definitions().getFirst().function.description);
        }

        @Test
        void shouldMergeToolsFromDifferentProviders() {
            registry.registerProvider(createProvider("p1", 10,
                    Map.of("read_file", newEchoTool("read_file", "reads", ToolExposure.DIRECT))));
            registry.registerProvider(createProvider("p2", 20,
                    Map.of("write_file", newEchoTool("write_file", "writes", ToolExposure.DIRECT))));

            var mat = registry.materialize();
            var names = mat.definitions().stream().map(t -> t.function.name).sorted().toList();
            assertEquals(List.of("read_file", "write_file"), names);
        }

        @Test
        void shouldRemoveToolsOnProviderUnregistration() {
            registry.registerProvider(createProvider("temp", 10,
                    Map.of("echo", newEchoTool("echo", "echo", ToolExposure.DIRECT))));
            assertEquals(1, registry.materialize().definitions().size());

            registry.unregisterProvider("temp");
            assertEquals(0, registry.materialize().definitions().size());
        }
    }

    @Nested
    class Materialize {
        @Test
        void shouldReturnEmptyWhenNoProviders() {
            var mat = registry.materialize();
            assertTrue(mat.definitions().isEmpty());
        }

        @Test
        void shouldIncludeDirectToolsInDefinitions() {
            registry.registerProvider(createProvider("test", 10, Map.of(
                    "alpha", newEchoTool("alpha", "alpha", ToolExposure.DIRECT),
                    "beta", newEchoTool("beta", "beta", ToolExposure.DIRECT)
            )));

            var mat = registry.materialize();
            var names = mat.definitions().stream().map(t -> t.function.name).sorted().toList();

            assertEquals(List.of("alpha", "beta"), names);
        }

        @Test
        void shouldOmitHiddenToolsFromDefinitions() {
            registry.registerProvider(createProvider("test", 10, Map.of(
                    "visible", newEchoTool("visible", "visible", ToolExposure.DIRECT),
                    "hidden", newEchoTool("hidden", "hidden", ToolExposure.HIDDEN)
            )));

            var mat = registry.materialize();
            assertEquals(List.of("visible"), mat.definitions().stream().map(t -> t.function.name).toList());

            var hidden = mat.getDispatchMap().get("hidden");
            assertNotNull(hidden);
            var result = hidden.execute("{\"msg\":\"test\"}", ctx);
            assertTrue(result.isCompleted());
        }

        @Test
        void shouldOmitDeferredToolsFromDefinitions() {
            registry.registerProvider(createProvider("test", 10, Map.of(
                    "direct", newEchoTool("direct", "direct", ToolExposure.DIRECT),
                    "deferred", newEchoTool("deferred", "deferred", ToolExposure.DEFERRED)
            )));

            var mat = registry.materialize();
            assertEquals(List.of("direct"), mat.definitions().stream().map(t -> t.function.name).toList());

            var deferred = mat.getDispatchMap().get("deferred");
            assertNotNull(deferred);
            var result = deferred.execute("{\"msg\":\"test\"}", ctx);
            assertTrue(result.isCompleted());
        }

        @Test
        void shouldDefaultToDirectWhenExposureNotSet() {
            var tool = newEchoTool("default", "no exposure set", null);
            assertEquals(ToolExposure.DIRECT, tool.getExposure());
        }
    }

    @Nested
    class DispatchMap {
        @Test
        void shouldFindAndExecuteToolByName() {
            registry.registerProvider(createProvider("test", 10,
                    Map.of("echo", newEchoTool("echo", "echo", ToolExposure.DIRECT))));

            var mat = registry.materialize();
            var tool = mat.getDispatchMap().get("echo");
            assertNotNull(tool);
            var result = tool.execute("{\"msg\":\"hello\"}", ctx);
            assertTrue(result.isCompleted());
            assertTrue(result.getResult().contains("hello"));
        }

        @Test
        void shouldReturnNullForUnknownTool() {
            registry.registerProvider(createProvider("test", 10,
                    Map.of("echo", newEchoTool("echo", "echo", ToolExposure.DIRECT))));

            var mat = registry.materialize();
            assertNull(mat.getDispatchMap().get("nonexistent"));
        }
    }

    @Nested
    class ExcludedTools {
        @Test
        void shouldHideExcludedToolFromDefinitionsAndDispatch() {
            registry.excludeTools(Set.of("drop"));
            registry.registerProvider(createProvider("test", 10, Map.of(
                    "keep", newEchoTool("keep", "keep", ToolExposure.DIRECT),
                    "drop", newEchoTool("drop", "drop", ToolExposure.DIRECT)
            )));

            var mat = registry.materialize();

            assertEquals(List.of("keep"), mat.definitions().stream().map(t -> t.function.name).toList());
            assertNull(mat.getDispatchMap().get("drop"));
            assertEquals(List.of("keep"), registry.getToolCalls().stream().map(ToolCall::getName).toList());
        }

        @Test
        void shouldMatchExcludedNamesCaseInsensitivelyAndTrimmed() {
            registry.excludeTools(Set.of(" Web_Fetch "));
            registry.registerProvider(createProvider("test", 10,
                    Map.of("web_fetch", newEchoTool("web_fetch", "fetch", ToolExposure.DIRECT))));

            assertNull(registry.materialize().getDispatchMap().get("web_fetch"));
        }

        @Test
        void shouldKeepExclusionWhenDeriving() {
            registry.registerProvider(createProvider("test", 10, Map.of(
                    "keep", newEchoTool("keep", "keep", ToolExposure.DIRECT),
                    "drop", newEchoTool("drop", "drop", ToolExposure.DIRECT)
            )));
            registry.excludeTools(Set.of("drop"));

            var derived = ToolRegistryFactory.derive(registry, Set.of("keep", "drop"));

            assertEquals(List.of("keep"), derived.getToolCalls().stream().map(ToolCall::getName).toList());
            assertEquals(Set.of("drop"), derived.excludedToolNames());
        }
    }

    @Nested
    class Factory {
        @Test
        void shouldCreateRegistryWithBuiltinTools() {
            var factoryRegistry = ToolRegistryFactory.create(new FactoryContext(Platform.WINDOWS_X64, null, false));

            var mat = factoryRegistry.materialize();
            var names = mat.definitions().stream().map(t -> t.function.name).toList();

            assertTrue(names.contains("read_file"));
            assertTrue(names.contains("write_file"));
        }

        @Test
        void shouldApplyDisabledToolsToFactoryRegistry() {
            var factoryRegistry = ToolRegistryFactory.create(
                    new FactoryContext(Platform.WINDOWS_X64, null, false, Set.of("web_fetch", "web_search")));

            var names = factoryRegistry.materialize().getDispatchMap().keySet();

            assertFalse(names.contains("web_fetch"));
            assertFalse(names.contains("web_search"));
            assertTrue(names.contains("read_file"));
        }

        @Test
        void shouldExposeReadFileAndAsyncTaskOutputOnLinux() {
            var factoryRegistry = ToolRegistryFactory.create(new FactoryContext(Platform.LINUX_X64, null, false));

            var names = factoryRegistry.materialize().definitions().stream().map(t -> t.function.name).toList();

            assertTrue(names.contains("read_file"));
            assertTrue(names.contains("async_task_output"));
        }
    }

    // -- inner types --

    static class SimpleToolProvider implements ToolProvider {
        private final String id;
        private final int priority;
        private final Map<String, ToolCall> tools;

        SimpleToolProvider(String id, int priority, Map<String, ToolCall> tools) {
            this.id = id;
            this.priority = priority;
            this.tools = tools;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public int priority() {
            return priority;
        }

        @Override
        public Map<String, ToolCall> provide() {
            return tools;
        }
    }

    static class LateServerProvider implements ToolProvider {
        private final AtomicInteger calls;

        LateServerProvider(AtomicInteger calls) {
            this.calls = calls;
        }

        @Override
        public String id() {
            return "late-server";
        }

        @Override
        public RefreshPolicy refreshPolicy() {
            return RefreshPolicy.ONCE_NON_EMPTY;
        }

        @Override
        public Map<String, ToolCall> provide() {
            return calls.incrementAndGet() < 2
                    ? Map.of()
                    : Map.of("late_tool", newEchoTool("late_tool", "available", ToolExposure.DIRECT));
        }
    }

    static class EchoTool extends ToolCall {
        EchoTool(String name, String description) {
            setName(name);
            setDescription(description);
            setParameters(List.of(
                    ToolCallParameter.builder()
                            .name("msg")
                            .description("Message to echo")
                            .type(ToolCallParameterType.STRING)
                            .required(Boolean.TRUE)
                            .build()
            ));
        }

        @Override
        public ToolCallResult execute(String arguments) {
            return ToolCallResult.completed("echo: " + arguments);
        }
    }
}
