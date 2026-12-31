package ai.core.tool.mcp;

import ai.core.mcp.client.McpClientManager;
import ai.core.tool.ToolCall;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Verifies MCP standard tool annotations parsing and read-only concurrency classification.
 *
 * @author Stephen
 */
class McpToolCallsAnnotationsTest {
    private static McpSchema.Tool mcpTool(String name, McpSchema.ToolAnnotations annotations) {
        return McpSchema.Tool.builder()
                .name(name)
                .description(name)
                .annotations(annotations)
                .build();
    }

    @Test
    void marksReadOnlyNonDestructiveMcpToolAsConcurrentReadOnly() {
        var manager = mock(McpClientManager.class);
        var annotations = new McpSchema.ToolAnnotations("Search", Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, Boolean.FALSE, null);
        var tools = McpToolCalls.fromServer(manager, "docs", List.of(mcpTool("search_docs", annotations)), null, null, "docs");

        assertEquals(1, tools.size());
        var tool = tools.getFirst();
        assertEquals(Boolean.TRUE, tool.isReadOnlyHint());
        assertEquals(Boolean.FALSE, tool.isDestructiveHint());
        assertEquals(Boolean.TRUE, tool.isIdempotentHint());
        assertEquals(Boolean.FALSE, tool.isOpenWorldHint());
        assertEquals(ToolCall.ConcurrencyGroupType.READ_ONLY.getTypeName(), tool.getConcurrencyGroup());
        assertTrue(tool.isConcurrencySafe("{}"));
    }

    @Test
    void treatsReadOnlyWithUnspecifiedDestructiveHintAsConcurrentReadOnly() {
        var manager = mock(McpClientManager.class);
        var annotations = new McpSchema.ToolAnnotations("Get", Boolean.TRUE, null, null, null, null);
        var tools = McpToolCalls.fromServer(manager, "docs", List.of(mcpTool("get_doc", annotations)), null, null, "docs");

        var tool = tools.getFirst();
        assertEquals(Boolean.TRUE, tool.isReadOnlyHint());
        assertNull(tool.isDestructiveHint());
        assertEquals(ToolCall.ConcurrencyGroupType.READ_ONLY.getTypeName(), tool.getConcurrencyGroup());
        assertTrue(tool.isConcurrencySafe("{}"));
    }

    @Test
    void keepsContradictoryReadOnlyAndDestructiveToolExclusive() {
        var manager = mock(McpClientManager.class);
        var annotations = new McpSchema.ToolAnnotations("Danger", Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, null);
        var tools = McpToolCalls.fromServer(manager, "docs", List.of(mcpTool("weird_tool", annotations)), null, null, "docs");

        var tool = tools.getFirst();
        assertEquals(Boolean.TRUE, tool.isReadOnlyHint());
        assertEquals(Boolean.TRUE, tool.isDestructiveHint());
        assertNull(tool.getConcurrencyGroup());
        assertFalse(tool.isConcurrencySafe("{}"));
    }

    @Test
    void keepsUnannotatedAndMutatingMcpToolsExclusive() {
        var manager = mock(McpClientManager.class);
        var mutating = new McpSchema.ToolAnnotations("Write", Boolean.FALSE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, null);
        var tools = McpToolCalls.fromServer(manager, "docs", List.of(
                mcpTool("unannotated_tool", null),
                mcpTool("write_doc", mutating)
        ), null, null, "docs");

        assertEquals(2, tools.size());
        var unannotated = tools.get(0);
        assertNull(unannotated.isReadOnlyHint());
        assertNull(unannotated.isDestructiveHint());
        assertNull(unannotated.isIdempotentHint());
        assertNull(unannotated.isOpenWorldHint());
        assertNull(unannotated.getConcurrencyGroup());
        assertFalse(unannotated.isConcurrencySafe("{}"));

        var writer = tools.get(1);
        assertEquals(Boolean.FALSE, writer.isReadOnlyHint());
        assertEquals(Boolean.TRUE, writer.isDestructiveHint());
        assertNull(writer.getConcurrencyGroup());
        assertFalse(writer.isConcurrencySafe("{}"));
    }
}
