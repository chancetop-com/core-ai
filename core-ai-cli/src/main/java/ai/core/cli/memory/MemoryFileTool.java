package ai.core.cli.memory;

import ai.core.agent.ExecutionContext;
import ai.core.agent.budget.BudgetProfile;
import ai.core.cli.appserver.CanonicalPath;
import ai.core.tool.BuiltinTools;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.utils.JsonUtil;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

/**
 * A builtin file tool restricted to the memory directories of one workspace. Background memory agents hold the whole
 * conversation and run without an approval step, so the path check sits in the tool itself: the path is resolved
 * against the workspace, symlinks and {@code ..} included, and the wrapped tool only ever sees the resolved path.
 *
 * @author xander
 */
final class MemoryFileTool extends ToolCall {
    private static final String KNOWLEDGE = ".core-ai/knowledge";
    private static final String DAILY_LOGS = ".core-ai/daily-logs";
    private static final String EPISODES = ".core-ai/episodes";
    private static final String FILE_PARAM = "file_path";
    private static final String DIRECTORY_PARAM = "path";

    static List<ToolCall> allMemory(Path workspace) {
        return scoped(workspace, List.of(KNOWLEDGE, DAILY_LOGS, EPISODES));
    }

    static List<ToolCall> knowledgeOnly(Path workspace) {
        return scoped(workspace, List.of(KNOWLEDGE));
    }

    private static List<ToolCall> scoped(Path workspace, List<String> directories) {
        var root = CanonicalPath.ofOrNormalized(workspace.toAbsolutePath());
        var allowed = directories.stream().map(directory -> CanonicalPath.ofOrNormalized(root.resolve(directory))).toList();
        return BuiltinTools.FILE_OPERATIONS.stream().<ToolCall>map(tool -> new MemoryFileTool(tool, root, allowed)).toList();
    }

    private static String describe(List<Path> directories) {
        return directories.stream().map(Path::toString).collect(Collectors.joining(", "));
    }

    private final ToolCall delegate;
    private final Path workspace;
    private final List<Path> directories;
    private final String pathParam;

    private MemoryFileTool(ToolCall delegate, Path workspace, List<Path> directories) {
        super(delegate.getName(),
                delegate.getDescription() + "\n\nOnly these directories are accessible: " + describe(directories),
                delegate.getParameters());
        this.delegate = delegate;
        this.workspace = workspace;
        this.directories = directories;
        this.pathParam = delegate.getParameters().stream().anyMatch(param -> FILE_PARAM.equals(param.getName()))
                ? FILE_PARAM : DIRECTORY_PARAM;
    }

    @Override
    public ToolCallResult execute(String arguments) {
        return execute(arguments, ExecutionContext.empty());
    }

    @Override
    public ToolCallResult execute(String arguments, ExecutionContext context) {
        var args = parseArguments(arguments);
        var requested = getStringValue(args, pathParam);
        if (requested == null || requested.isBlank()) {
            if (FILE_PARAM.equals(pathParam)) return ToolCallResult.failed("Error: file_path parameter is required");
            requested = directories.getFirst().toString();
        }
        var resolved = resolve(requested);
        if (resolved == null) {
            return ToolCallResult.failed("Error: " + requested + " is outside the memory directories. Use an absolute path inside: "
                    + describe(directories));
        }
        args.put(pathParam, resolved.toString());
        return delegate.execute(JsonUtil.toJson(args), context);
    }

    private Path resolve(String requested) {
        try {
            var canonical = CanonicalPath.of(workspace.resolve(requested));
            if (canonical == null) return null;
            return directories.stream().anyMatch(canonical::startsWith) ? canonical : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    @Override
    public String getConcurrencyGroup() {
        return delegate.getConcurrencyGroup();
    }

    @Override
    public boolean isConcurrencySafe(String arguments) {
        return delegate.isConcurrencySafe(arguments);
    }

    @Override
    public long getTimeoutMs() {
        return delegate.getTimeoutMs();
    }

    @Override
    public BudgetProfile budgetProfile(String arguments, ExecutionContext context) {
        return delegate.budgetProfile(arguments, context);
    }
}
