package ai.core.server.trace.service;

import ai.core.server.domain.User;
import ai.core.server.rbac.RoleRegistry;
import ai.core.server.rbac.TraceScopeMode;
import ai.core.server.user.UserStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TraceVisibilityResolverTest {
    private final UserStore userStore = mock(UserStore.class);
    private final RoleRegistry roleRegistry = mock(RoleRegistry.class);
    private final TraceVisibilityResolver resolver = resolver();

    @Test
    void adminIsUnrestricted() {
        when(userStore.get("admin")).thenReturn(Optional.of(user("admin", "admin", "internal")));

        assertTrue(resolver.resolve("admin").unrestricted());
    }

    @Test
    void unconfiguredRoleSeesItselfOnly() {
        when(userStore.get("u1")).thenReturn(Optional.of(user("u1", "user", "internal")));
        when(roleRegistry.traceScope("user")).thenReturn(TraceScopeMode.SELF);

        var visibility = resolver.resolve("u1");

        assertFalse(visibility.unrestricted());
        assertTrue(visibility.canSee("u1"));
        assertFalse(visibility.canSee("u2"));
        assertEquals(List.of("u1"), visibility.scopedUserIdsOrNull());
    }

    @Test
    void apiScopeAddsEveryApiUserAndCachesTheSet() {
        when(userStore.get("developer")).thenReturn(Optional.of(user("developer", "developer", "internal")));
        when(roleRegistry.traceScope("developer")).thenReturn(TraceScopeMode.API);
        when(userStore.listUserIdsByType(eq("api"), anyInt())).thenReturn(List.of("api:a", "api:b"));

        var visibility = resolver.resolve("developer");
        resolver.resolve("developer");

        assertEquals(Set.of("developer", "api:a", "api:b"), Set.copyOf(visibility.scopedUserIdsOrNull()));
        verify(userStore, times(1)).listUserIdsByType(eq("api"), anyInt());
    }

    @Test
    void allScopeIsUnrestricted() {
        when(userStore.get("ops")).thenReturn(Optional.of(user("ops", "ops-lead", "internal")));
        when(roleRegistry.traceScope("ops-lead")).thenReturn(TraceScopeMode.ALL);

        assertTrue(resolver.resolve("ops").unrestricted());
    }

    @Test
    void unknownUserFallsBackToSelf() {
        when(userStore.get("ghost")).thenReturn(Optional.empty());

        assertEquals(List.of("ghost"), resolver.resolve("ghost").scopedUserIdsOrNull());
    }

    @Test
    void visibleUsersReturnsTheScopedSet() {
        when(userStore.get("developer")).thenReturn(Optional.of(user("developer", "developer", "internal")));
        when(roleRegistry.traceScope("developer")).thenReturn(TraceScopeMode.API);
        when(userStore.listUserIdsByType(eq("api"), anyInt())).thenReturn(List.of("api:a"));
        when(userStore.listByIds(any())).thenReturn(List.of(
                user("api:a", "api", "api"),
                user("developer", "developer", "internal")));

        var users = resolver.visibleUsers("developer");

        assertEquals(2, users.size());
        verify(userStore).listUserIdsByType(eq("api"), anyInt());
        verify(userStore).listByIds(argThat(ids -> Set.copyOf(ids).equals(Set.of("api:a", "developer"))));
    }

    private TraceVisibilityResolver resolver() {
        var resolver = new TraceVisibilityResolver();
        resolver.userStore = userStore;
        resolver.roleRegistry = roleRegistry;
        return resolver;
    }

    private User user(String id, String role, String userType) {
        var user = new User();
        user.id = id;
        user.name = id;
        user.role = role;
        user.userType = userType;
        return user;
    }
}
