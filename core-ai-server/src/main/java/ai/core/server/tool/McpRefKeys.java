package ai.core.server.tool;

import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolRegistryEntry;

import java.util.Map;

/**
 * Shared MCP server lookup-key resolution used by both tool registration and approval policy matching.
 *
 * @author Stephen
 */
public final class McpRefKeys {
    public static String resolveServerName(String name) {
        if (name == null) return null;
        if (name.startsWith(ToolRegistryService.CONFIG_PREFIX)) {
            return name.substring(ToolRegistryService.CONFIG_PREFIX.length());
        }
        return name;
    }

    public static String resolveLookupKey(ToolRef ref, Map<String, ToolRegistryEntry> tools) {
        if (ref == null) return null;
        var parsed = ToolRef.parseMcpToolId(ref.id, ref.source);
        if (parsed != null) {
            return parsed.serverId() == null ? null : resolveServerName(parsed.serverId());
        }
        var entry = tools != null && ref.id != null ? tools.get(ref.id) : null;
        var name = entry != null ? resolveServerName(entry.id) : null;
        if (name == null) {
            name = ref.source != null ? resolveServerName(ref.source) : resolveServerName(ref.id);
        }
        return name;
    }

    private McpRefKeys() {
    }
}
