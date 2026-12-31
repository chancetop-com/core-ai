package ai.core.session.checkpoint;

import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.domain.FunctionCall;
import ai.core.tool.tools.EditFileTool;
import ai.core.tool.tools.HashEditFileTool;
import ai.core.tool.tools.WriteFileTool;
import ai.core.utils.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Agent lifecycle that snapshots workspace files before file-mutating tool executions so turns can be rewound.
 *
 * @author Stephen
 */
public class FileCheckpointLifecycle extends AbstractLifecycle {
    public static final String TURN_ID_CONTEXT_KEY = ExecutionContext.INTERNAL_VARIABLE_PREFIX + "checkpoint_turn_id";

    private static final Logger LOGGER = LoggerFactory.getLogger(FileCheckpointLifecycle.class);
    private static final Set<String> MUTATING_FILE_TOOLS = Set.of(
            WriteFileTool.TOOL_NAME,
            EditFileTool.TOOL_NAME,
            HashEditFileTool.TOOL_NAME
    );

    private final WorkspaceFileCheckpointer checkpointer;
    private final AtomicLong turnCounter = new AtomicLong();
    private volatile String activeTurnId;
    private volatile boolean explicitTurnPending;

    public FileCheckpointLifecycle(WorkspaceFileCheckpointer checkpointer) {
        this.checkpointer = Objects.requireNonNull(checkpointer, "checkpointer must not be null");
    }

    public WorkspaceFileCheckpointer checkpointer() {
        return checkpointer;
    }

    public String beginTurn(String turnId) {
        var resolved = turnId == null || turnId.isBlank() ? nextTurnId() : turnId;
        this.activeTurnId = resolved;
        this.explicitTurnPending = true;
        return resolved;
    }

    public String activeTurnId() {
        return activeTurnId;
    }

    @Override
    public void beforeAgentRun(AtomicReference<String> query, ExecutionContext executionContext) {
        if (executionContext != null && executionContext.isSubagent()) {
            ensureTurnId(executionContext);
            return;
        }
        if (explicitTurnPending) {
            explicitTurnPending = false;
            return;
        }
        var contextTurnId = turnIdFromContext(executionContext);
        activeTurnId = contextTurnId != null ? contextTurnId : nextTurnId();
    }

    @Override
    public void beforeTool(FunctionCall functionCall, ExecutionContext executionContext) {
        try {
            if (functionCall == null || functionCall.function == null) return;
            var toolName = functionCall.function.name;
            if (!MUTATING_FILE_TOOLS.contains(toolName)) return;
            var args = parseArguments(functionCall.function.arguments);
            if (args.isEmpty()) return;
            var targetPaths = extractTargetPaths(toolName, args);
            if (targetPaths.isEmpty()) return;

            var turnId = ensureTurnId(executionContext);
            var workspaceRoot = resolveWorkspaceRoot(executionContext);
            for (var rawPath : targetPaths) {
                var resolved = resolveTargetPath(rawPath, workspaceRoot);
                checkpointer.snapshotBeforeMutation(turnId, resolved, toolName);
            }
        } catch (RuntimeException e) {
            LOGGER.warn("checkpoint beforeTool failed, continuing fail-open: {}", e.getMessage());
        }
    }

    private String ensureTurnId(ExecutionContext context) {
        var current = activeTurnId;
        if (current != null && !current.isBlank()) return current;
        var fromContext = turnIdFromContext(context);
        var resolved = fromContext != null ? fromContext : nextTurnId();
        activeTurnId = resolved;
        return resolved;
    }

    private String turnIdFromContext(ExecutionContext context) {
        if (context == null) return null;
        var value = context.getCustomVariable(TURN_ID_CONTEXT_KEY);
        return value instanceof String s && !s.isBlank() ? s : null;
    }

    private String nextTurnId() {
        return "turn-" + turnCounter.incrementAndGet();
    }

    private Path resolveWorkspaceRoot(ExecutionContext context) {
        if (checkpointer.workspaceRoot() != null) return checkpointer.workspaceRoot();
        if (context == null) return null;
        var workspace = context.getCustomVariable("workspace");
        if (workspace instanceof Path path) return path.toAbsolutePath().normalize();
        if (workspace instanceof String s && !s.isBlank()) return Path.of(s).toAbsolutePath().normalize();
        return null;
    }

    private Path resolveTargetPath(String rawPath, Path workspaceRoot) {
        var path = Path.of(rawPath);
        if (workspaceRoot != null && !path.isAbsolute()) {
            return workspaceRoot.resolve(path).normalize();
        }
        return path.toAbsolutePath().normalize();
    }

    private List<String> extractTargetPaths(String toolName, Map<String, Object> args) {
        var paths = new ArrayList<String>();
        addIfNonBlank(paths, args.get("file_path"));
        if (paths.isEmpty()) {
            addIfNonBlank(paths, args.get("path"));
        }
        if (HashEditFileTool.TOOL_NAME.equals(toolName)) {
            addHashEditPaths(paths, args.get("edits"));
        }
        return paths;
    }

    private void addHashEditPaths(List<String> paths, Object rawEdits) {
        if (!(rawEdits instanceof List<?> list)) return;
        for (var item : list) {
            if (item instanceof Map<?, ?> edit) {
                addIfNonBlank(paths, edit.get("path"));
                addIfNonBlank(paths, edit.get("move"));
            }
        }
    }

    private void addIfNonBlank(List<String> paths, Object value) {
        if (value instanceof String s && !s.isBlank()) {
            paths.add(s);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseArguments(String arguments) {
        if (arguments == null || arguments.isBlank()) return Map.of();
        try {
            return JsonUtil.fromJson(Map.class, arguments);
        } catch (RuntimeException e) {
            LOGGER.debug("failed to parse tool arguments for checkpointing: {}", e.getMessage());
            return Map.of();
        }
    }
}
