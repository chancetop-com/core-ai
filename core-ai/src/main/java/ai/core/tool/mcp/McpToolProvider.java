package ai.core.tool.mcp;

import ai.core.mcp.client.McpClientManager;
import ai.core.mcp.client.McpClientManagerRegistry;
import ai.core.tool.ToolCall;
import ai.core.tool.registry.ToolProvider;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Provides MCP tools from {@link McpClientManagerRegistry}.
 * <p>
 * The no-arg constructor enumerates all servers (CLI usage, {@link RefreshPolicy#EVERY_TURN}).
 * The parameterized constructor targets a specific server with optional tool filtering
 * (Server usage, with configurable {@link RefreshPolicy}).
 * <p>
 * In desktop snapshot mode the provider only reads the manager's tool snapshot: it never connects
 * or reconnects on the caller's thread. Cross-server name conflicts are resolved by server name
 * order, and a name longer than 64 characters is rejected instead of being truncated.
 *
 * @author Lim Chen
 */
public class McpToolProvider implements ToolProvider {
    public static final String MCP = "mcp";
    static final int MAX_TOOL_NAME_LENGTH = 64;

    private final String id;
    private final McpClientManager manager;
    private final String lookupKey;
    private final String serverName;
    private final List<String> includes;
    private final RefreshPolicy refreshPolicy;

    public McpToolProvider() {
        this.id = MCP;
        this.lookupKey = null;
        this.serverName = null;
        this.manager = null;
        this.includes = null;
        this.refreshPolicy = RefreshPolicy.EVERY_TURN;
    }

    // serverName == lookupKey
    public McpToolProvider(String lookupKey, McpClientManager manager, List<String> includes, RefreshPolicy refreshPolicy) {
        this(lookupKey, lookupKey, manager, includes, refreshPolicy);
    }

    // serverName for display, lookupKey for manager
    public McpToolProvider(String lookupKey, String serverName, McpClientManager manager, List<String> includes, RefreshPolicy refreshPolicy) {
        this.id = MCP + ":" + serverName;
        this.lookupKey = lookupKey;
        this.serverName = serverName;
        this.manager = manager;
        this.includes = includes;
        this.refreshPolicy = refreshPolicy;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public int priority() {
        return 3;
    }

    @Override
    public RefreshPolicy refreshPolicy() {
        return refreshPolicy;
    }

    @Override
    public Map<String, ToolCall> provide() {
        var mgr = manager != null ? manager : McpClientManagerRegistry.getManager();
        if (mgr == null) return Map.of();
        List<String> servers;
        if (lookupKey != null) {
            if (!mgr.hasServer(lookupKey)) return Map.of();
            servers = List.of(lookupKey);
        } else {
            var names = mgr.getServerNames();
            if (names == null || names.isEmpty()) return Map.of();
            servers = new ArrayList<>(names);
            servers.sort(String::compareTo);
        }
        if (mgr.isSnapshotMode()) {
            return fromSnapshots(mgr, servers);
        }
        return fromLive(mgr, servers);
    }

    private Map<String, ToolCall> fromLive(McpClientManager mgr, List<String> servers) {
        var map = new LinkedHashMap<String, ToolCall>();
        var winners = new LinkedHashMap<String, String>();
        for (var server : servers) {
            var tools = new ArrayList<ToolCall>(McpToolCalls.from(mgr, List.of(server), includes, null, serverName));
            tools.sort(Comparator.comparing(ToolCall::getName));
            for (var tc : tools) {
                var winner = winners.get(tc.getName());
                if (winner != null) {
                    if (!winner.equals(server)) {
                        mgr.recordToolConflict(tc.getName(), winner, server);
                    }
                    continue;
                }
                map.put(tc.getName(), tc);
                winners.put(tc.getName(), server);
            }
        }
        return map;
    }

    private Map<String, ToolCall> fromSnapshots(McpClientManager mgr, List<String> servers) {
        var ordered = new ArrayList<>(servers);
        ordered.sort(String::compareTo);
        var map = new LinkedHashMap<String, ToolCall>();
        var winners = new LinkedHashMap<String, String>();
        for (var server : ordered) {
            var snapshot = mgr.toolSnapshot(server).orElse(null);
            if (snapshot == null) continue;
            var display = serverName != null ? serverName : server;
            var sortedSnapshot = new ArrayList<>(snapshot);
            sortedSnapshot.sort(Comparator.comparing(McpSchema.Tool::name, Comparator.nullsLast(Comparator.naturalOrder())));
            for (var tool : sortedSnapshot) {
                var winner = winners.get(tool.name());
                if (winner != null) {
                    mgr.recordToolConflict(tool.name(), winner, server);
                    continue;
                }
                var calls = McpToolCalls.fromServer(mgr, server, List.of(tool), includes, null, display);
                if (calls.isEmpty()) continue;
                map.put(tool.name(), calls.getFirst());
                winners.put(tool.name(), server);
            }
        }
        return map;
    }
}
