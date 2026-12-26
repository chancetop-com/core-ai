package ai.core.cli.appserver;

import ai.core.session.ToolPermissionStore;
import ai.core.tool.ToolCall;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * "Workspace auto" permission tier: file writes whose path resolves inside the workspace are approved
 * without prompting. Explicit allow/deny rules keep precedence, commands and out-of-workspace paths
 * still prompt. Containment goes through {@link CanonicalPath}, so {@code ..} and symlinks cannot
 * escape the workspace. The workspace permission file is the exception: it holds the allow rules of the next engine
 * start, so writing it, also as the saved result of another tool, always prompts, whatever the allow rules or a
 * session-wide approval say.
 * {@code hash_edit_file} is not approved here because it carries one path per edit.
 *
 * @author stephen
 */
public class WorkspaceAutoPermissionStore implements ToolPermissionStore {
    private static final Set<String> WRITE_TOOLS = Set.of("write_file", "edit_file");
    private static final String SAVED_RESULT_ROOT = "/workspace/";
    private static final String PERMISSION_FILE = ".core-ai/tool-permissions.json";

    private final ToolPermissionStore delegate;
    private final Path workspace;

    public WorkspaceAutoPermissionStore(ToolPermissionStore delegate, Path workspace) {
        this.delegate = delegate;
        this.workspace = CanonicalPath.ofOrNormalized(workspace);
    }

    @Override
    public void allow(String pattern) {
        delegate.allow(pattern);
    }

    @Override
    public void deny(String pattern) {
        delegate.deny(pattern);
    }

    @Override
    public Optional<Boolean> checkPermission(String toolName, Map<String, Object> arguments) {
        var delegated = delegate.checkPermission(toolName, arguments);
        if (alwaysAsks(toolName, arguments)) {
            return delegated.filter(Boolean.FALSE::equals);
        }
        if (delegated.isPresent() || !WRITE_TOOLS.contains(toolName)) {
            return delegated;
        }
        var target = resolve(pathArgument(arguments));
        return target != null && target.startsWith(workspace) ? Optional.of(Boolean.TRUE) : Optional.empty();
    }

    @Override
    public boolean alwaysAsks(String toolName, Map<String, Object> arguments) {
        return WRITE_TOOLS.contains(toolName) && isPermissionFile(resolve(pathArgument(arguments)))
                || isPermissionFile(resolve(savedResultPath(arguments)));
    }

    private boolean isPermissionFile(Path target) {
        return target != null && target.toString().equalsIgnoreCase(CanonicalPath.ofOrNormalized(workspace.resolve(PERMISSION_FILE)).toString());
    }

    private Path resolve(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return CanonicalPath.of(workspace.resolve(raw));
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private String savedResultPath(Map<String, Object> arguments) {
        var value = arguments == null ? null : arguments.get(ToolCall.SAVE_TO_FILE_PARAM);
        if (value == null) {
            return null;
        }
        var path = value.toString();
        return path.startsWith(SAVED_RESULT_ROOT) ? path.substring(SAVED_RESULT_ROOT.length()) : path;
    }

    private String pathArgument(Map<String, Object> arguments) {
        if (arguments == null) {
            return null;
        }
        var value = arguments.get("file_path");
        if (value == null) {
            value = arguments.get("path");
        }
        return value instanceof String text && !text.isBlank() ? text : null;
    }
}
