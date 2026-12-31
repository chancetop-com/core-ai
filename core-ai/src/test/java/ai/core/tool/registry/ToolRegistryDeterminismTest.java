package ai.core.tool.registry;

import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Verifies deterministic tool ordering across equal-priority providers, unordered maps,
 * and ordered providers in {@link ToolRegistry}.
 *
 * @author Stephen
 */
class ToolRegistryDeterminismTest {
    private static ToolCall stubTool(String name, String description) {
        return new StubTool(name, description);
    }

    private static List<String> definitionNames(ToolRegistry registry) {
        return registry.materialize().definitions().stream()
                .map(t -> t.function.name)
                .toList();
    }

    @Test
    void equalPriorityProvidersMaterializeInProviderIdOrderRegardlessOfRegistrationOrder() {
        var registryA = new ToolRegistry();
        registryA.registerProvider(new MapToolProvider("provider-c", 10, linkedMap("tool_c")));
        registryA.registerProvider(new MapToolProvider("provider-a", 10, linkedMap("tool_a")));
        registryA.registerProvider(new MapToolProvider("provider-b", 10, linkedMap("tool_b")));

        var registryB = new ToolRegistry();
        registryB.registerProvider(new MapToolProvider("provider-b", 10, linkedMap("tool_b")));
        registryB.registerProvider(new MapToolProvider("provider-c", 10, linkedMap("tool_c")));
        registryB.registerProvider(new MapToolProvider("provider-a", 10, linkedMap("tool_a")));

        assertEquals(List.of("tool_a", "tool_b", "tool_c"), definitionNames(registryA));
        assertEquals(definitionNames(registryA), definitionNames(registryB));
        assertEquals(
                List.of("tool_a", "tool_b", "tool_c"),
                registryA.getToolCalls().stream().map(ToolCall::getName).toList()
        );
    }

    @Test
    void equalPriorityNameConflictResolvesByProviderIdOrder() {
        var registry = new ToolRegistry();
        registry.registerProvider(new MapToolProvider("zeta", 10,
                Map.of("shared", stubTool("shared", "from-zeta"))));
        registry.registerProvider(new MapToolProvider("alpha", 10,
                Map.of("shared", stubTool("shared", "from-alpha"))));

        var materialization = registry.materialize();

        assertEquals("from-alpha", materialization.definitions().getFirst().function.description);
        assertEquals("alpha", materialization.getToolProviderIndex().get("shared"));
    }

    @Test
    void unorderedMapProvidersMaterializeToolsSortedByName() {
        var hashMap = new HashMap<String, ToolCall>();
        hashMap.put("zebra", stubTool("zebra", "z"));
        hashMap.put("alpha", stubTool("alpha", "a"));
        hashMap.put("middle", stubTool("middle", "m"));
        hashMap.put("beta", stubTool("beta", "b"));

        var immutableMap = Map.of(
                "omega", stubTool("omega", "o"),
                "delta", stubTool("delta", "d"),
                "gamma", stubTool("gamma", "g")
        );

        var registry = new ToolRegistry();
        registry.registerProvider(new MapToolProvider("p1-hash", 5, hashMap));
        registry.registerProvider(new MapToolProvider("p2-immutable", 6, immutableMap));

        assertEquals(
                List.of("alpha", "beta", "middle", "zebra", "delta", "gamma", "omega"),
                definitionNames(registry)
        );
    }

    @Test
    void orderedMapProvidersPreserveEncounterOrder() {
        var linked = new LinkedHashMap<String, ToolCall>();
        linked.put("zebra", stubTool("zebra", "z"));
        linked.put("alpha", stubTool("alpha", "a"));
        linked.put("middle", stubTool("middle", "m"));

        var sorted = new TreeMap<String, ToolCall>();
        sorted.put("y_tool", stubTool("y_tool", "y"));
        sorted.put("x_tool", stubTool("x_tool", "x"));

        var registry = new ToolRegistry();
        registry.registerProvider(new MapToolProvider("p1-linked", 5, linked));
        registry.registerProvider(new MapToolProvider("p2-tree", 6, sorted));

        assertEquals(List.of("zebra", "alpha", "middle", "x_tool", "y_tool"), definitionNames(registry));
    }

    @Test
    void builtinToolProviderPreservesToolListOrderAndIsUnmodifiable() {
        var tools = List.of(
                stubTool("zeta", "z"),
                stubTool("alpha", "a"),
                stubTool("mu", "m")
        );
        var provider = new BuiltinToolProvider("custom-builtin", tools);

        var provided = provider.provide();
        assertEquals(List.of("zeta", "alpha", "mu"), new ArrayList<>(provided.keySet()));
        assertThrows(UnsupportedOperationException.class, () -> provided.put("extra", stubTool("extra", "e")));

        var registry = new ToolRegistry();
        registry.registerProvider(provider);
        assertEquals(List.of("zeta", "alpha", "mu"), definitionNames(registry));
    }

    private Map<String, ToolCall> linkedMap(String... names) {
        var map = new LinkedHashMap<String, ToolCall>();
        for (var name : names) {
            map.put(name, stubTool(name, name));
        }
        return map;
    }

    private static final class MapToolProvider implements ToolProvider {
        private final String id;
        private final int priority;
        private final Map<String, ToolCall> tools;

        MapToolProvider(String id, int priority, Map<String, ToolCall> tools) {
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

    private static final class StubTool extends ToolCall {
        StubTool(String name, String description) {
            setName(name);
            setDescription(description);
            setParameters(List.of());
        }

        @Override
        public ToolCallResult execute(String arguments) {
            return ToolCallResult.completed(arguments);
        }
    }
}
