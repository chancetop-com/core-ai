package ai.core.server.knowledge.tool;

import ai.core.tool.ToolCall;
import ai.core.tool.registry.ToolProvider;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Registers the read-only knowledge tools of one chat session. Tools hold the session scope, not cached content, so
 * every call reads live data under the session user's current access.
 *
 * @author xander
 */
public class KnowledgeToolProvider implements ToolProvider {
    public static final String ID = "knowledge";

    private final Map<String, ToolCall> tools;

    public KnowledgeToolProvider(KnowledgeToolScope scope) {
        var map = new LinkedHashMap<String, ToolCall>();
        map.put(KnowledgeGrepTool.TOOL_NAME, KnowledgeGrepTool.create(scope));
        map.put(KnowledgeReadTool.TOOL_NAME, KnowledgeReadTool.create(scope));
        map.put(KnowledgeLsTool.TOOL_NAME, KnowledgeLsTool.create(scope));
        if (!scope.proposeKbIds().isEmpty()) {
            map.put(KnowledgeProposeTool.TOOL_NAME, KnowledgeProposeTool.create(scope));
        }
        tools = Map.copyOf(map);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public int priority() {
        return 10;
    }

    @Override
    public RefreshPolicy refreshPolicy() {
        return RefreshPolicy.ONCE;
    }

    @Override
    public Map<String, ToolCall> provide() {
        return tools;
    }

    @Override
    public boolean inheritInSubagent() {
        return false;
    }
}
