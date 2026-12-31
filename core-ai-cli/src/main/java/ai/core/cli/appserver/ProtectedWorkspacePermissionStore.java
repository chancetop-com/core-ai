package ai.core.cli.appserver;

import ai.core.session.ToolPermissionStore;
import ai.core.tool.ToolCall;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Guards sensitive workspace configuration files that control future approvals or command hooks
 * ({@code .core-ai/tool-permissions.json} and {@code .core-ai/hooks.json}). Writing or editing
 * them, including via {@code save_to_file}, always requires explicit approval regardless of allow
 * rules, session approvals, or workspace-auto mode. Explicit deny rules still take precedence.
 *
 * @author xander
 */
public class ProtectedWorkspacePermissionStore implements ToolPermissionStore {
    static final Set<String> WRITE_TOOLS = Set.of("write_file", "edit_file");
    private static final String SAVED_RESULT_ROOT = "/workspace/";
    private static final List<String> PROTECTED_FILES = List.of(
            ".core-ai/tool-permissions.json",
            ".core-ai/hooks.json"
    );

    public static ToolPermissionStore protect(ToolPermissionStore delegate, Path workspace) {
        if (delegate == null || workspace == null || delegate instanceof ProtectedWorkspacePermissionStore) {
            return delegate;
        }
        return new ProtectedWorkspacePermissionStore(delegate, workspace);
    }

    static ToolPermissionStore forPolicy(String approvalPolicy, ToolPermissionStore delegate, Path workspace) {
        if ("workspace-auto".equals(approvalPolicy)) {
            return new WorkspaceAutoPermissionStore(delegate, workspace);
        }
        return new ProtectedWorkspacePermissionStore(delegate, workspace);
    }

    private final ToolPermissionStore delegate;
    private final Path workspace;

    public ProtectedWorkspacePermissionStore(ToolPermissionStore delegate, Path workspace) {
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
        return delegated;
    }

    @Override
    public boolean alwaysAsks(String toolName, Map<String, Object> arguments) {
        return WRITE_TOOLS.contains(toolName) && isProtectedTarget(pathArgument(arguments))
                || isProtectedTarget(savedResultPath(arguments));
    }

    Path workspace() {
        return workspace;
    }

    Path resolve(String raw) {
        if (raw == null) return null;
        try {
            return CanonicalPath.of(workspace.resolve(raw));
        } catch (InvalidPathException e) {
            return null;
        }
    }

    String pathArgument(Map<String, Object> arguments) {
        if (arguments == null) return null;
        var value = arguments.get("file_path");
        if (value == null) value = arguments.get("path");
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    private boolean isProtectedTarget(String raw) {
        if (raw == null || raw.isBlank()) return false;
        Path rawPath;
        try {
            rawPath = workspace.resolve(raw);
        } catch (InvalidPathException e) {
            return false;
        }
        var canonical = CanonicalPath.of(rawPath);
        // Dangling symlinks or unresolvable symlink chains fail closed so they cannot create
        // or overwrite a protected workspace config file without explicit approval.
        if (canonical == null) return true;
        var normalizedRaw = rawPath.toAbsolutePath().normalize().toString();
        var canonicalText = canonical.toString();
        for (var relative : PROTECTED_FILES) {
            if (matchesProtected(rawPath, normalizedRaw, canonical, canonicalText, workspace.resolve(relative))) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesProtected(Path rawPath, String normalizedRaw, Path canonical, String canonicalText, Path protectedRaw) {
        var protectedCanonical = CanonicalPath.ofOrNormalized(protectedRaw);
        if (canonicalText.equalsIgnoreCase(protectedCanonical.toString())
                || normalizedRaw.equalsIgnoreCase(protectedRaw.toAbsolutePath().normalize().toString())
                || sameExistingFile(canonical, protectedCanonical)
                || sameExistingFile(rawPath, protectedRaw)) {
            return true;
        }
        var linkTarget = symlinkTarget(protectedRaw);
        return linkTarget != null && canonicalText.equalsIgnoreCase(linkTarget.toString());
    }

    private Path symlinkTarget(Path path) {
        try {
            if (!Files.isSymbolicLink(path)) return null;
            var target = Files.readSymbolicLink(path);
            var parent = path.getParent();
            var resolved = target.isAbsolute() || parent == null ? target : parent.resolve(target);
            return CanonicalPath.ofOrNormalized(resolved);
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }

    private boolean sameExistingFile(Path first, Path second) {
        try {
            return Files.exists(first) && Files.exists(second) && Files.isSameFile(first, second);
        } catch (IOException e) {
            return false;
        }
    }

    private String savedResultPath(Map<String, Object> arguments) {
        var value = arguments == null ? null : arguments.get(ToolCall.SAVE_TO_FILE_PARAM);
        if (value == null) return null;
        var path = value.toString();
        return path.startsWith(SAVED_RESULT_ROOT) ? path.substring(SAVED_RESULT_ROOT.length()) : path;
    }
}
