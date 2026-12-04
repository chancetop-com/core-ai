package ai.core.server.apiuser;

import ai.core.server.domain.User;
import ai.core.server.user.UserStore;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.RoleRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PermissionServiceTest {
    @Test
    void manageImpliesView() {
        var service = service("ops", List.of(PermissionCodes.GATEWAY_MANAGE));

        assertTrue(service.has("u1", PermissionCodes.GATEWAY_VIEW));
    }

    @Test
    void manageImpliesCall() {
        var service = service("ops", List.of(PermissionCodes.APITOOL_MANAGE));

        assertTrue(service.has("u1", PermissionCodes.APITOOL_CALL));
    }

    @Test
    void implicationStaysInsideItsDomain() {
        var service = service("ops", List.of(PermissionCodes.GATEWAY_MANAGE));

        assertFalse(service.has("u1", PermissionCodes.MCP_VIEW));
        assertFalse(service.has("u1", "gateway.images"));
    }

    @Test
    void viewDoesNotImplyManage() {
        var service = service("ops", List.of(PermissionCodes.GATEWAY_VIEW));

        assertFalse(service.has("u1", PermissionCodes.GATEWAY_MANAGE));
    }

    @Test
    void adminIsAWildcard() {
        var service = service("admin", List.of(RoleRegistry.ALL_PERMISSIONS));

        assertTrue(service.has("u1", PermissionCodes.GATEWAY_VIEW));
        assertTrue(service.has("u1", PermissionCodes.GATEWAY_MANAGE));
        assertTrue(service.hasInternalPermission("u1", PermissionCodes.AGENT_MANAGE));
    }

    @Test
    void hasInternalPermissionRejectsApiUsersWhileActionCheckExemptsThem() {
        var apiUser = apiUser("api-1", null);
        var store = mock(UserStore.class);
        when(store.get("api-1")).thenReturn(Optional.of(apiUser));
        var service = new PermissionService();
        service.userStore = store;
        service.roleRegistry = mock(RoleRegistry.class);

        assertTrue(service.has("api-1", PermissionCodes.AGENT_MANAGE));
        assertFalse(service.hasInternalPermission("api-1", PermissionCodes.AGENT_MANAGE));
    }

    @Test
    void ownsApiUserMatchesOnlyManagerToItsOwnSubUsers() {
        var managerA = apiUser("mgr-a", null);
        var managerB = apiUser("mgr-b", null);
        var subA = apiUser("sub-a", "mgr-a");
        var subB = apiUser("sub-b", "mgr-b");
        var internal = new User();
        internal.id = "internal-1";
        internal.userType = "internal";
        var store = mock(UserStore.class);
        when(store.get("mgr-a")).thenReturn(Optional.of(managerA));
        when(store.get("mgr-b")).thenReturn(Optional.of(managerB));
        when(store.get("sub-a")).thenReturn(Optional.of(subA));
        when(store.get("sub-b")).thenReturn(Optional.of(subB));
        when(store.get("internal-1")).thenReturn(Optional.of(internal));
        var service = new PermissionService();
        service.userStore = store;
        service.roleRegistry = mock(RoleRegistry.class);

        assertTrue(service.ownsApiUser("mgr-a", "sub-a"));
        assertFalse(service.ownsApiUser("mgr-a", "sub-b"));
        assertFalse(service.ownsApiUser("mgr-a", "mgr-b"));
        assertFalse(service.ownsApiUser("mgr-a", "internal-1"));
        assertFalse(service.ownsApiUser("sub-a", "sub-b"));
        assertFalse(service.ownsApiUser("internal-1", "sub-a"));
    }

    private User apiUser(String id, String ownerId) {
        var user = new User();
        user.id = id;
        user.userType = "api";
        user.ownerId = ownerId;
        return user;
    }

    private PermissionService service(String role, List<String> permissions) {
        var service = new PermissionService();
        service.userStore = userStore(role);
        var registry = mock(RoleRegistry.class);
        when(registry.permissionsOf(role)).thenReturn(permissions);
        service.roleRegistry = registry;
        return service;
    }

    private UserStore userStore(String role) {
        var user = new User();
        user.id = "u1";
        user.role = role;
        var store = mock(UserStore.class);
        when(store.get("u1")).thenReturn(Optional.of(user));
        return store;
    }
}
