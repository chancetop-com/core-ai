package ai.core.server.knowledge;

import ai.core.server.apiuser.PermissionService;
import ai.core.server.knowledge.store.PgKnowledgeBaseRow;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.RoleRegistry;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author xander
 */
class KnowledgeAccessPolicyTest {
    private KnowledgeAccessPolicy policy;

    @BeforeEach
    void setUp() {
        var permissionService = mock(PermissionService.class);
        when(permissionService.permissionsOf("admin-user")).thenReturn(List.of(RoleRegistry.ALL_PERMISSIONS));
        when(permissionService.permissionsOf("alice")).thenReturn(List.of(PermissionCodes.KNOWLEDGE_VIEW));
        when(permissionService.permissionsOf("bob")).thenReturn(List.of(PermissionCodes.KNOWLEDGE_VIEW));
        when(permissionService.hasInternalPermission("alice", PermissionCodes.KNOWLEDGE_VIEW)).thenReturn(Boolean.TRUE);
        when(permissionService.hasInternalPermission("api-user", PermissionCodes.KNOWLEDGE_VIEW)).thenReturn(Boolean.FALSE);
        policy = new KnowledgeAccessPolicy();
        policy.permissionService = permissionService;
    }

    @Test
    void rejectsApiUsers() {
        policy.requireInternalUser("alice");
        assertThrows(ForbiddenException.class, () -> policy.requireInternalUser("api-user"));
        assertThrows(ForbiddenException.class, () -> policy.requireInternalUser(null));
    }

    @Test
    void resolvesRoleFromOwnershipMembershipAndVisibility() {
        var base = base("PRIVATE", false, null);
        assertEquals(KnowledgeRole.OWNER, policy.resolveRole(base, "owner"));
        assertEquals(KnowledgeRole.ADMIN, policy.resolveRole(base, "admin-user"));
        assertNull(policy.resolveRole(base, "bob"));
        base.memberRole = "EDITOR";
        assertEquals(KnowledgeRole.EDITOR, policy.resolveRole(base, "bob"));
        assertEquals(KnowledgeRole.VIEWER, policy.resolveRole(base("PUBLIC", true, null), "bob"));
    }

    @Test
    void hidesPrivateSpaceAndBlocksInsufficientRole() {
        var privateBase = base("PRIVATE", true, null);
        assertThrows(NotFoundException.class, () -> policy.require(privateBase, "bob", KnowledgeRole.VIEWER, KnowledgeChannel.WEB));

        var publicBase = base("PUBLIC", true, null);
        assertEquals(KnowledgeRole.VIEWER, policy.require(publicBase, "bob", KnowledgeRole.VIEWER, KnowledgeChannel.WEB));
        assertThrows(ForbiddenException.class, () -> policy.require(publicBase, "bob", KnowledgeRole.EDITOR, KnowledgeChannel.WEB));
    }

    @Test
    void blocksCliWhenSpaceDisallowsIt() {
        var base = base("PRIVATE", false, "ADMIN");
        assertEquals(KnowledgeRole.ADMIN, policy.require(base, "bob", KnowledgeRole.EDITOR, KnowledgeChannel.WEB));
        assertThrows(ForbiddenException.class, () -> policy.require(base, "bob", KnowledgeRole.VIEWER, KnowledgeChannel.CLI));
        assertFalse(policy.visible(base, KnowledgeRole.ADMIN, KnowledgeChannel.CLI));
        assertTrue(policy.visible(base, KnowledgeRole.ADMIN, KnowledgeChannel.WEB));
    }

    @Test
    void archivedSpaceIsOnlyVisibleToAdmins() {
        var base = base("PUBLIC", true, null);
        base.status = KnowledgeValues.BASE_ARCHIVED;
        assertThrows(NotFoundException.class, () -> policy.require(base, "bob", KnowledgeRole.VIEWER, KnowledgeChannel.WEB));
        assertFalse(policy.visible(base, KnowledgeRole.VIEWER, KnowledgeChannel.WEB));
        assertEquals(KnowledgeRole.OWNER, policy.require(base, "owner", KnowledgeRole.ADMIN, KnowledgeChannel.WEB));
    }

    private PgKnowledgeBaseRow base(String visibility, boolean allowCli, String memberRole) {
        var row = new PgKnowledgeBaseRow();
        row.id = "kb-1";
        row.ownerUserId = "owner";
        row.visibility = visibility;
        row.allowCliAccess = allowCli;
        row.status = KnowledgeValues.BASE_ACTIVE;
        row.memberRole = memberRole;
        return row;
    }
}
