package ai.core.cli.appserver;

import ai.core.session.ToolPermissionStore;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * "Workspace auto" permission tier: file writes whose path resolves inside the workspace are approved
 * without prompting. Explicit allow/deny rules keep precedence, commands and out-of-workspace paths
 * still prompt. Containment goes through {@link CanonicalPath}, so {@code ..} and symlinks cannot
 * escape the workspace. Sensitive workspace configuration files are protected by
 * {@link ProtectedWorkspacePermissionStore}. {@code hash_edit_file} is not approved here because it
 * carries one path per edit.
 *
 * @author stephen
 */
public class WorkspaceAutoPermissionStore extends ProtectedWorkspacePermissionStore {
    public WorkspaceAutoPermissionStore(ToolPermissionStore delegate, Path workspace) {
        super(delegate, workspace);
    }

    @Override
    public Optional<Boolean> checkPermission(String toolName, Map<String, Object> arguments) {
        var checked = super.checkPermission(toolName, arguments);
        if (alwaysAsks(toolName, arguments) || checked.isPresent() || !WRITE_TOOLS.contains(toolName)) {
            return checked;
        }
        var target = resolve(pathArgument(arguments));
        return target != null && target.startsWith(workspace()) ? Optional.of(Boolean.TRUE) : Optional.empty();
    }
}
