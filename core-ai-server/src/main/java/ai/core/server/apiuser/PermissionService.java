package ai.core.server.apiuser;

import ai.core.server.domain.User;
import ai.core.server.rbac.RoleRegistry;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import core.framework.web.exception.ForbiddenException;

import java.util.List;

/**
 * Unified permission checks for all users.
 * <p>
 * Resource-level: {@link #check(String, String, String)} — whitelist of (resourceType, resourceId),
 * unconfigured users are unrestricted, configured users must match exactly.
 * Action-level: {@link #check(String, String)} — RBAC role based (admin wildcard, manage implies view).
 * API users ({@code userType=api}) are exempt from action checks; their perimeter is key scope +
 * resource whitelist + quota.
 *
 * @author stephen
 */
public class PermissionService {
    public static final String RESOURCE_TYPE_AGENT = "agent";
    // MCP Hub resource whitelist for API users: resourceId is the ToolRegistryEntry id of the MCP server
    public static final String RESOURCE_TYPE_MCP_SERVER = "mcp-server";
    // API-Tool Hub resource whitelist for API users: resourceId is the Service API app name
    public static final String RESOURCE_TYPE_API_APP = "api-app";
    private static final String USER_TYPE_API = "api";

    @Inject
    UserStore userStore;
    @Inject
    RoleRegistry roleRegistry;

    public void check(String userId, String resourceType, String resourceId) {
        var user = userStore.get(userId).orElse(null);
        if (user == null || user.permissions == null || user.permissions.isEmpty()) return;
        if (!hasResourcePermission(user, resourceType, resourceId)) {
            throw new ForbiddenException("no permission to access " + resourceType + " " + resourceId);
        }
    }

    public void check(String userId, String permission) {
        if (!has(userId, permission)) {
            throw new ForbiddenException("permission required: " + permission);
        }
    }

    /** Non-throwing variant of {@link #check} for whitelist filtering (returns true when the user is unrestricted). */
    public boolean checkResource(String userId, String resourceType, String resourceId) {
        var user = userStore.get(userId).orElse(null);
        if (user == null || user.permissions == null || user.permissions.isEmpty()) return true;
        return hasResourcePermission(user, resourceType, resourceId);
    }

    public boolean has(String userId, String permission) {
        var user = userStore.get(userId).orElse(null);
        if (user == null) return false;
        if (USER_TYPE_API.equals(user.userType)) return true;
        return hasRolePermission(user, permission);
    }

    public boolean hasInternalPermission(String userId, String permission) {
        var user = userStore.get(userId).orElse(null);
        if (user == null || USER_TYPE_API.equals(user.userType)) return false;
        return hasRolePermission(user, permission);
    }

    public boolean isApiUser(String userId) {
        var user = userStore.get(userId).orElse(null);
        return user != null && USER_TYPE_API.equals(user.userType);
    }

    /** Human platform admin by role only: permission grants and API users never count. */
    public boolean isAdmin(String userId) {
        if (userId == null) return false;
        var user = userStore.get(userId).orElse(null);
        return user != null && RoleRegistry.ROLE_ADMIN.equals(user.role);
    }

    public boolean ownsApiUser(String managerUserId, String subUserId) {
        if (managerUserId == null || subUserId == null) return false;
        var manager = userStore.get(managerUserId).orElse(null);
        if (manager == null || !USER_TYPE_API.equals(manager.userType) || manager.ownerId != null) return false;
        var subUser = userStore.get(subUserId).orElse(null);
        return subUser != null && USER_TYPE_API.equals(subUser.userType) && managerUserId.equals(subUser.ownerId);
    }

    public List<String> permissionsOf(String userId) {
        var user = userStore.get(userId).orElse(null);
        if (user == null) return List.of();
        return roleRegistry.permissionsOf(user.role);
    }

    private boolean hasRolePermission(User user, String permission) {
        var permissions = roleRegistry.permissionsOf(user.role);
        if (permissions.contains(RoleRegistry.ALL_PERMISSIONS)) return true;
        if (permissions.contains(permission)) return true;
        if (permission.endsWith(".view")) {
            return permissions.contains(permission.substring(0, permission.length() - ".view".length()) + ".manage");
        }
        if (permission.endsWith(".call")) {
            return permissions.contains(permission.substring(0, permission.length() - ".call".length()) + ".manage");
        }
        return false;
    }

    private boolean hasResourcePermission(User user, String resourceType, String resourceId) {
        if (user.permissions == null || user.permissions.isEmpty()) return false;
        for (var permission : user.permissions) {
            if (resourceType.equals(permission.resourceType) && resourceId.equals(permission.resourceId)) {
                return true;
            }
        }
        return false;
    }
}
