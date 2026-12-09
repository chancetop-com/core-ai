package ai.core.server.knowledge;

import ai.core.server.agent.AgentDefinitionQuery;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.domain.AgentStatus;
import ai.core.server.knowledge.store.PgKnowledgeBaseRow;
import ai.core.server.knowledge.store.PgKnowledgeBaseStore;
import ai.core.server.knowledge.store.PgKnowledgeMemberRow;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.apiuser.PermissionService;
import core.framework.db.UncheckedSQLException;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Knowledge space lifecycle: create, configure, transfer, archive, hard delete and membership.
 *
 * @author xander
 */
public class KnowledgeBaseService {
    private static final int MAX_NAME_LENGTH = 100;

    @Inject
    PgKnowledgeBaseStore baseStore;
    @Inject
    KnowledgeAccessPolicy accessPolicy;
    @Inject
    PermissionService permissionService;
    AgentDefinitionStore agentDefinitionStore;

    public void agentDefinitionStore(AgentDefinitionStore store) {
        this.agentDefinitionStore = store;
    }

    public Access create(String userId, CreateBase request) {
        accessPolicy.requireInternalUser(userId);
        var now = ZonedDateTime.now();
        var row = new PgKnowledgeBaseRow();
        row.id = UUID.randomUUID().toString();
        row.name = name(request.name());
        row.description = request.description();
        row.ownerUserId = userId;
        row.visibility = KnowledgeValues.visibility(request.visibility());
        row.allowCliAccess = request.allowCliAccess() != null ? request.allowCliAccess() : KnowledgeValues.VISIBILITY_PUBLIC.equals(row.visibility);
        row.pinnedBudget = pinnedBudget(request.pinnedBudget(), KnowledgeValues.DEFAULT_PINNED_BUDGET);
        row.defaultStaleDays = staleDays(request.defaultStaleDays());
        row.status = KnowledgeValues.BASE_ACTIVE;
        row.createdAt = now;
        row.updatedAt = now;
        try {
            baseStore.insert(row);
        } catch (UncheckedSQLException e) {
            throw duplicateName(e, row.name);
        }
        return new Access(row, KnowledgeRole.OWNER);
    }

    public List<Access> list(String userId, KnowledgeChannel channel) {
        accessPolicy.requireInternalUser(userId);
        var rows = accessPolicy.isPlatformAdmin(userId)
                ? baseStore.listAll(userId)
                : baseStore.listAccessible(userId, KnowledgeValues.VISIBILITY_PUBLIC);
        var result = new ArrayList<Access>(rows.size());
        for (var row : rows) {
            var role = accessPolicy.resolveRole(row, userId);
            if (accessPolicy.visible(row, role, channel)) result.add(new Access(row, role));
        }
        return result;
    }

    public Access get(String userId, String kbId, KnowledgeRole required, KnowledgeChannel channel) {
        accessPolicy.requireInternalUser(userId);
        var row = baseStore.get(kbId, userId).orElseThrow(() -> new NotFoundException("knowledge base not found, id=" + kbId));
        var role = accessPolicy.require(row, userId, required, channel);
        return new Access(row, role);
    }

    public Access requireWritable(String userId, String kbId, KnowledgeRole required, KnowledgeChannel channel) {
        var access = get(userId, kbId, required, channel);
        if (!KnowledgeValues.BASE_ACTIVE.equals(access.base().status)) {
            throw new ConflictException("knowledge base is archived, id=" + kbId);
        }
        return access;
    }

    public Access update(String userId, String kbId, UpdateBase request, KnowledgeChannel channel) {
        var access = requireWritable(userId, kbId, KnowledgeRole.ADMIN, channel);
        var row = access.base();
        if (request.name() != null) row.name = name(request.name());
        if (request.description() != null) row.description = request.description();
        if (request.visibility() != null) {
            var nextVisibility = KnowledgeValues.visibility(request.visibility());
            if (KnowledgeValues.VISIBILITY_PUBLIC.equals(row.visibility)
                && KnowledgeValues.VISIBILITY_PRIVATE.equals(nextVisibility)) {
                requireNoPublishedAgentReferences(kbId);
            }
            row.visibility = nextVisibility;
        }
        if (request.allowCliAccess() != null) row.allowCliAccess = request.allowCliAccess();
        if (request.pinnedBudget() != null) row.pinnedBudget = pinnedBudget(request.pinnedBudget(), row.pinnedBudget);
        if (request.defaultStaleDays() != null) row.defaultStaleDays = request.defaultStaleDays() == 0 ? null : staleDays(request.defaultStaleDays());
        row.updatedAt = ZonedDateTime.now();
        try {
            baseStore.update(row);
        } catch (UncheckedSQLException e) {
            throw duplicateName(e, row.name);
        }
        return access;
    }

    public Access transferOwner(String userId, String kbId, String newOwnerId, KnowledgeChannel channel) {
        var access = requireWritable(userId, kbId, KnowledgeRole.ADMIN, channel);
        if (access.role() != KnowledgeRole.OWNER && !accessPolicy.isPlatformAdmin(userId)) {
            throw new ForbiddenException("only the owner or a platform admin can transfer a knowledge base");
        }
        requireInternalTarget(newOwnerId);
        var row = access.base();
        var previousOwner = row.ownerUserId;
        if (previousOwner.equals(newOwnerId)) return access;
        row.ownerUserId = newOwnerId;
        row.updatedAt = ZonedDateTime.now();
        try {
            baseStore.update(row);
        } catch (UncheckedSQLException e) {
            throw duplicateName(e, row.name);
        }
        baseStore.deleteMember(kbId, newOwnerId);
        baseStore.upsertMember(member(kbId, previousOwner, KnowledgeRole.ADMIN, userId));
        return new Access(row, accessPolicy.resolveRole(row, userId));
    }

    public Access archive(String userId, String kbId, KnowledgeChannel channel) {
        var access = requireWritable(userId, kbId, KnowledgeRole.ADMIN, channel);
        var row = access.base();
        row.status = KnowledgeValues.BASE_ARCHIVED;
        row.updatedAt = ZonedDateTime.now();
        baseStore.update(row);
        return access;
    }

    public void delete(String userId, String kbId, KnowledgeChannel channel) {
        var access = get(userId, kbId, KnowledgeRole.ADMIN, channel);
        if (access.role() != KnowledgeRole.OWNER && !accessPolicy.isPlatformAdmin(userId)) {
            throw new ForbiddenException("only the owner or a platform admin can delete a knowledge base");
        }
        if (!KnowledgeValues.BASE_ARCHIVED.equals(access.base().status)) {
            throw new ConflictException("archive the knowledge base before deleting it, id=" + kbId);
        }
        baseStore.delete(kbId);
    }

    public List<PgKnowledgeMemberRow> listMembers(String userId, String kbId, KnowledgeChannel channel) {
        get(userId, kbId, KnowledgeRole.ADMIN, channel);
        return baseStore.listMembers(kbId);
    }

    public PgKnowledgeMemberRow putMember(String userId, String kbId, String memberId, String role, KnowledgeChannel channel) {
        var access = requireWritable(userId, kbId, KnowledgeRole.ADMIN, channel);
        if (memberId.equals(access.base().ownerUserId)) throw new BadRequestException("the owner is not a member, transfer ownership instead");
        KnowledgeRole memberRole;
        try {
            memberRole = KnowledgeRole.parseMemberRole(role);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage(), "BAD_REQUEST", e);
        }
        requireInternalTarget(memberId);
        var row = member(kbId, memberId, memberRole, userId);
        baseStore.upsertMember(row);
        return row;
    }

    public void deleteMember(String userId, String kbId, String memberId, KnowledgeChannel channel) {
        var required = userId.equals(memberId) ? KnowledgeRole.VIEWER : KnowledgeRole.ADMIN;
        get(userId, kbId, required, channel);
        baseStore.deleteMember(kbId, memberId);
    }

    private void requireNoPublishedAgentReferences(String kbId) {
        if (agentDefinitionStore == null) return;
        var query = new AgentDefinitionQuery();
        query.status = AgentStatus.PUBLISHED.name();
        query.forkedFromIsNull = Boolean.TRUE;
        query.excludeSystemPrompt = true;
        query.limit = null;
        var referencing = new ArrayList<String>();
        for (var agent : agentDefinitionStore.find(query)) {
            var configs = agent.publishedConfig != null ? agent.publishedConfig.knowledgeConfig : agent.knowledgeConfig;
            if (configs != null && configs.stream().anyMatch(c -> c != null && kbId.equals(c.knowledgeBaseId))) {
                referencing.add(agent.name != null ? agent.name : agent.id);
            }
        }
        if (!referencing.isEmpty()) {
            throw new ConflictException("cannot change visibility to PRIVATE while published agents mount this space: "
                + String.join(", ", referencing));
        }
    }

    private void requireInternalTarget(String targetUserId) {
        if (targetUserId == null || targetUserId.isBlank()
                || !permissionService.hasInternalPermission(targetUserId, PermissionCodes.KNOWLEDGE_VIEW)) {
            throw new BadRequestException("user must be an internal user with " + PermissionCodes.KNOWLEDGE_VIEW + ", userId=" + targetUserId);
        }
    }

    private PgKnowledgeMemberRow member(String kbId, String memberId, KnowledgeRole role, String createdBy) {
        var row = new PgKnowledgeMemberRow();
        row.kbId = kbId;
        row.userId = memberId;
        row.role = role.name();
        row.createdBy = createdBy;
        row.createdAt = ZonedDateTime.now();
        return row;
    }

    private String name(String raw) {
        if (raw == null || raw.isBlank()) throw new BadRequestException("name is required");
        var value = raw.trim();
        if (value.length() > MAX_NAME_LENGTH) throw new BadRequestException("name is longer than " + MAX_NAME_LENGTH + " characters");
        return value;
    }

    private Integer pinnedBudget(Integer value, Integer fallback) {
        if (value == null) return fallback;
        if (value < 0 || value > KnowledgeValues.MAX_PINNED_BUDGET) {
            throw new BadRequestException("pinned_budget must be between 0 and " + KnowledgeValues.MAX_PINNED_BUDGET);
        }
        return value;
    }

    private Integer staleDays(Integer value) {
        if (value == null) return null;
        if (value < 1 || value > KnowledgeValues.MAX_STALE_DAYS) {
            throw new BadRequestException("default_stale_days must be between 1 and " + KnowledgeValues.MAX_STALE_DAYS);
        }
        return value;
    }

    private RuntimeException duplicateName(UncheckedSQLException e, String name) {
        if (e.errorType == UncheckedSQLException.ErrorType.INTEGRITY_CONSTRAINT_VIOLATION) {
            return new ConflictException("an active knowledge base with this name already exists for the owner, name=" + name);
        }
        return e;
    }

    public record Access(PgKnowledgeBaseRow base, KnowledgeRole role) {
    }

    public record CreateBase(String name, String description, String visibility, Boolean allowCliAccess, Integer pinnedBudget,
                             Integer defaultStaleDays) {
    }

    public record UpdateBase(String name, String description, String visibility, Boolean allowCliAccess, Integer pinnedBudget,
                             Integer defaultStaleDays) {
    }
}
