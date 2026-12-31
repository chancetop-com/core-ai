package ai.core.tool.mcp;

import ai.core.mcp.client.McpClientManager;
import ai.core.tool.registry.ToolProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies deterministic server and tool ordering in {@link McpToolProvider}.
 *
 * @author Stephen
 */
class McpToolProviderDeterminismTest {
    private static McpSchema.Tool mcpTool(String name) {
        return McpSchema.Tool.builder().name(name).description(name).build();
    }

    @Test
    void snapshotModeOrdersServersAndToolsDeterministicallyAndResolvesConflictsByServerName() {
        var manager = mock(McpClientManager.class);
        var servers = new LinkedHashSet<>(List.of("zeta-server", "alpha-server"));
        when(manager.getServerNames()).thenReturn(servers);
        when(manager.isSnapshotMode()).thenReturn(Boolean.TRUE);
        when(manager.toolSnapshot("zeta-server")).thenReturn(Optional.of(List.of(
                mcpTool("z_tool"),
                mcpTool("shared_tool"),
                mcpTool("a_tool")
        )));
        when(manager.toolSnapshot("alpha-server")).thenReturn(Optional.of(List.of(
                mcpTool("m_tool"),
                mcpTool("shared_tool"),
                mcpTool("b_tool")
        )));

        var provider = new McpToolProvider(null, null, manager, null, ToolProvider.RefreshPolicy.EVERY_TURN);
        var provided = provider.provide();

        assertEquals(
                List.of("b_tool", "m_tool", "shared_tool", "a_tool", "z_tool"),
                new ArrayList<>(provided.keySet())
        );
        assertEquals("[MCP:alpha-server] shared_tool", provided.get("shared_tool").getDescription());
        verify(manager).recordToolConflict("shared_tool", "alpha-server", "zeta-server");
    }

    @Test
    void liveModeOrdersServersAndToolsDeterministically() {
        var manager = mock(McpClientManager.class);
        var servers = new LinkedHashSet<>(List.of("zeta-server", "alpha-server"));
        when(manager.getServerNames()).thenReturn(servers);
        when(manager.isSnapshotMode()).thenReturn(Boolean.FALSE);
        when(manager.hasServer("zeta-server")).thenReturn(Boolean.TRUE);
        when(manager.hasServer("alpha-server")).thenReturn(Boolean.TRUE);
        when(manager.safeListTools("zeta-server")).thenReturn(List.of(
                mcpTool("z_tool"),
                mcpTool("a_tool")
        ));
        when(manager.safeListTools("alpha-server")).thenReturn(List.of(
                mcpTool("d_tool"),
                mcpTool("b_tool")
        ));

        var provider = new McpToolProvider(null, null, manager, null, ToolProvider.RefreshPolicy.EVERY_TURN);
        var provided = provider.provide();

        assertEquals(
                List.of("b_tool", "d_tool", "a_tool", "z_tool"),
                new ArrayList<>(provided.keySet())
        );
    }

    @Test
    void liveModeResolvesCrossServerConflictsByServerNameAndRecordsConflict() {
        var manager = mock(McpClientManager.class);
        var servers = new LinkedHashSet<>(List.of("zeta-server", "alpha-server"));
        when(manager.getServerNames()).thenReturn(servers);
        when(manager.isSnapshotMode()).thenReturn(Boolean.FALSE);
        when(manager.hasServer("zeta-server")).thenReturn(Boolean.TRUE);
        when(manager.hasServer("alpha-server")).thenReturn(Boolean.TRUE);
        when(manager.safeListTools("zeta-server")).thenReturn(List.of(
                mcpTool("z_tool"),
                mcpTool("shared_tool")
        ));
        when(manager.safeListTools("alpha-server")).thenReturn(List.of(
                mcpTool("shared_tool"),
                mcpTool("a_tool")
        ));

        var provider = new McpToolProvider(null, null, manager, null, ToolProvider.RefreshPolicy.EVERY_TURN);
        var provided = provider.provide();

        assertEquals(
                List.of("a_tool", "shared_tool", "z_tool"),
                new ArrayList<>(provided.keySet())
        );
        assertEquals("[MCP:alpha-server] shared_tool", provided.get("shared_tool").getDescription());
        verify(manager).recordToolConflict("shared_tool", "alpha-server", "zeta-server");
    }
}
