package ai.core.tool.registry;

import ai.core.tool.ToolCall;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The default-deny allowlist hides tools from the model and dispatch alike, including tools from
 * providers registered after the restriction was set.
 *
 * @author stephen
 */
class ToolRegistryRestrictTest {
    private static Map<String, ToolCall> tools() {
        return Map.of(
                "read_file", ToolRegistryTest.newEchoTool("read_file", "read", ToolExposure.DIRECT),
                "write_file", ToolRegistryTest.newEchoTool("write_file", "write", ToolExposure.DIRECT),
                "shell", ToolRegistryTest.newEchoTool("shell", "shell", ToolExposure.DIRECT));
    }

    @Test
    void restrictToKeepsOnlyAllowlistedToolsInDefinitionsAndDispatch() {
        var registry = new ToolRegistry();
        registry.registerProvider(ToolRegistryTest.createProvider("p", 1, tools()));

        registry.restrictTo(Set.of("READ_FILE", "missing_tool"));
        var materialization = registry.materialize();

        assertEquals(Set.of("read_file"), materialization.getDispatchMap().keySet());
        assertEquals(List.of("read_file"), materialization.definitions().stream().map(t -> t.function.name).toList());
    }

    @Test
    void restrictionAlsoCoversProvidersRegisteredAfter() {
        var registry = new ToolRegistry();
        registry.registerProvider(ToolRegistryTest.createProvider("p", 1, tools()));
        registry.restrictTo(Set.of("read_file"));
        registry.materialize();

        registry.registerProvider(ToolRegistryTest.createProvider("late", 2, Map.of(
                "late_tool", ToolRegistryTest.newEchoTool("late_tool", "late", ToolExposure.DIRECT),
                "read_file", ToolRegistryTest.newEchoTool("read_file", "read again", ToolExposure.DIRECT))));
        var materialization = registry.materialize();

        assertEquals(Set.of("read_file"), materialization.getDispatchMap().keySet());
    }

    @Test
    void excludedToolsStayExcludedInsideTheAllowlist() {
        var registry = new ToolRegistry();
        registry.registerProvider(ToolRegistryTest.createProvider("p", 1, tools()));

        registry.excludeTools(Set.of("write_file"));
        registry.restrictTo(Set.of("read_file", "write_file"));

        assertEquals(Set.of("read_file"), registry.materialize().getDispatchMap().keySet());
    }

    @Test
    void nullRemovesTheRestrictionAndEmptySetAllowsNothing() {
        var registry = new ToolRegistry();
        registry.registerProvider(ToolRegistryTest.createProvider("p", 1, tools()));
        registry.materialize();

        registry.restrictTo(Set.of("read_file"));
        assertEquals(1, registry.materialize().getDispatchMap().size());

        registry.restrictTo(null);
        assertEquals(3, registry.materialize().getDispatchMap().size());

        registry.restrictTo(Set.of());
        assertTrue(registry.materialize().getDispatchMap().isEmpty());
        assertTrue(registry.materialize().definitions().isEmpty());
    }
}
