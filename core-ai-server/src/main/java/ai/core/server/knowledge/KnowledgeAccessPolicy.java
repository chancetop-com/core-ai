package ai.core.server.knowledge;

import ai.core.server.apiuser.PermissionService;
import ai.core.server.knowledge.store.PgKnowledgeBaseRow;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.RoleRegistry;
import core.framework.inject.Inject;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;

/**
 * Resolves a caller's role inside a knowledge space and fails closed: API users are rejected outright, spaces the caller
 * cannot read look absent, and spaces without {@code allow_cli_access} are invisible to core-ai-cli.
 *
 * @author xander
 */
public class KnowledgeAccessPolicy {
    @Inject
    PermissionService permissionService;

    public void requireInternalUser(String userId) {
        if (userId == null || !permissionService.hasInternalPermission(userId, PermissionCodes.KNOWLEDGE_VIEW)) {
            throw new ForbiddenException("knowledge base requires an internal user with " + PermissionCodes.KNOWLEDGE_VIEW);
        }
    }

    public boolean isPlatformAdmin(String userId) {
        return permissionService.permissionsOf(userId).contains(RoleRegistry.ALL_PERMISSIONS);
    }

    public KnowledgeRole resolveRole(PgKnowledgeBaseRow base, String userId) {
        if (userId.equals(base.ownerUserId)) return KnowledgeRole.OWNER;
        if (isPlatformAdmin(userId)) return KnowledgeRole.ADMIN;
        if (base.memberRole != null) return KnowledgeRole.parseMemberRole(base.memberRole);
        if (KnowledgeValues.VISIBILITY_PUBLIC.equals(base.visibility)) return KnowledgeRole.VIEWER;
        return null;
    }

    public boolean visible(PgKnowledgeBaseRow base, KnowledgeRole role, KnowledgeChannel channel) {
        if (role == null) return false;
        if (KnowledgeValues.BASE_ARCHIVED.equals(base.status) && !role.atLeast(KnowledgeRole.ADMIN)) return false;
        return channel != KnowledgeChannel.CLI || Boolean.TRUE.equals(base.allowCliAccess);
    }

    public KnowledgeRole require(PgKnowledgeBaseRow base, String userId, KnowledgeRole required, KnowledgeChannel channel) {
        var role = resolveRole(base, userId);
        if (role == null || KnowledgeValues.BASE_ARCHIVED.equals(base.status) && !role.atLeast(KnowledgeRole.ADMIN)) {
            throw new NotFoundException("knowledge base not found, id=" + base.id);
        }
        if (channel == KnowledgeChannel.CLI && !Boolean.TRUE.equals(base.allowCliAccess)) {
            throw new ForbiddenException("knowledge base is not available to core-ai-cli, id=" + base.id);
        }
        if (!role.atLeast(required)) {
            throw new ForbiddenException("knowledge base requires role " + required + ", current role " + role);
        }
        return role;
    }
}
