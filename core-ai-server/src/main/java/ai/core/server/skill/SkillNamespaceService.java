package ai.core.server.skill;

import ai.core.api.server.skill.CreateSkillNamespaceRequest;
import ai.core.api.server.skill.SkillDefinitionView;
import ai.core.api.server.skill.SkillNamespaceView;
import ai.core.api.server.skill.TransferSkillNamespaceRequest;
import ai.core.api.server.skill.TransferSkillNamespaceResponse;
import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillNamespace;
import ai.core.server.domain.SkillSourceType;
import ai.core.server.skill.quality.SkillQualityPolicyService;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import core.framework.log.ActionLogContext;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Owns shared skill namespace registration and in-place namespace transfers. Namespace transfers never
 * republish skill content; they only rewrite namespace/qualifiedName/revision/updatedBy and record an alias
 * plus an immutable audit row in one transaction.
 *
 * @author core-ai
 */
public class SkillNamespaceService {
    private static final Logger LOGGER = LoggerFactory.getLogger(SkillNamespaceService.class);
    private static final int MAX_DESCRIPTION_LENGTH = 500;
    private static final int MAX_REASON_LENGTH = 500;
    private static final String EXEMPTION_WARNING = "quality exemption was keyed by the old qualified name '%s' and does not"
        + " automatically apply after transfer; review the skill quality policy if the exemption is still needed";

    private static TransferSkillNamespaceResponse response(SkillDefinitionView skill,
                                                           String fromNamespace, String toNamespace,
                                                           boolean aliasCreated, List<String> warnings) {
        var response = new TransferSkillNamespaceResponse();
        response.skill = skill;
        response.fromNamespace = fromNamespace;
        response.toNamespace = toNamespace;
        response.aliasCreated = aliasCreated;
        response.warnings = warnings;
        return response;
    }

    private static SkillNamespaceView toView(SkillNamespace namespace) {
        var view = new SkillNamespaceView();
        view.name = namespace.name;
        view.description = namespace.description;
        view.createdBy = namespace.createdBy;
        view.createdAt = namespace.createdAt;
        return view;
    }

    @Inject
    SkillNamespaceStore namespaceStore;

    @Inject
    SkillStore skillStore;

    @Inject
    SkillService skillService;

    @Inject
    UserStore userStore;

    @Inject
    SkillQualityPolicyService policyService;

    public SkillNamespaceView createNamespace(String actorUserId, CreateSkillNamespaceRequest request) {
        requireHuman(actorUserId);
        var name = requireValidNamespace(request == null ? null : request.name);
        var description = normalizedDescription(request == null ? null : request.description);

        if (namespaceStore.getNamespace(name).isPresent()) {
            throw new ConflictException("skill namespace already exists: " + name, "SKILL_NAMESPACE_ALREADY_EXISTS");
        }
        if (skillStore.countByNamespace(name) > 0) {
            throw new ConflictException("skill namespace name is already used by existing skills: " + name,
                "SKILL_NAMESPACE_IN_USE");
        }
        if (userStore.existsByNameIgnoreCase(name)) {
            throw new ConflictException("skill namespace conflicts with an existing user name: " + name,
                "SKILL_NAMESPACE_CONFLICT");
        }

        var namespace = new SkillNamespace();
        namespace.name = name;
        namespace.description = description;
        namespace.createdBy = actorUserId;
        namespace.createdAt = ZonedDateTime.now();
        if (!namespaceStore.insertNamespace(namespace)) {
            throw new ConflictException("skill namespace already exists: " + name, "SKILL_NAMESPACE_ALREADY_EXISTS");
        }
        LOGGER.info("skill namespace created, name={}, createdBy={}", name, actorUserId);
        return toView(namespace);
    }

    public List<SkillNamespaceView> listNamespaces() {
        return namespaceStore.listNamespaces().stream().map(SkillNamespaceService::toView).toList();
    }

    public TransferSkillNamespaceResponse transfer(String actorUserId, String skillId, TransferSkillNamespaceRequest request) {
        requireHuman(actorUserId);
        var targetNamespace = requireValidNamespace(request == null ? null : request.targetNamespace);
        var reason = normalizedReason(request == null ? null : request.reason);
        boolean createAlias = request == null || request.createAlias == null || request.createAlias;
        var expectedRevision = request == null ? null : request.expectedRevision;

        var entity = skillStore.get(skillId)
            .orElseThrow(() -> new NotFoundException("skill not found, id=" + skillId));
        requireOwnerOrAdmin(actorUserId, entity);
        requireTransferable(entity);
        if (namespaceStore.getNamespace(targetNamespace).isEmpty()) {
            throw new BadRequestException("skill namespace is not registered: " + targetNamespace,
                "SKILL_NAMESPACE_NOT_FOUND");
        }
        if (targetNamespace.equals(entity.namespace)) {
            return response(SkillViewMapper.toView(entity, userStore), entity.namespace, targetNamespace, false, List.of());
        }

        var command = new SkillTransferCommand(skillId, targetNamespace, actorUserId, expectedRevision, createAlias,
            reason, ZonedDateTime.now());
        var result = namespaceStore.transfer(command);
        if (!result.succeeded()) {
            throw transferFailure(result.failureCode());
        }
        invalidateCatalog();
        auditTransfer(actorUserId, result, reason);
        var warnings = exemptionWarnings(result.fromQualifiedName(), result.skill());
        return response(SkillViewMapper.toView(result.skill(), userStore), result.fromNamespace(), targetNamespace,
            result.aliasCreated(), warnings);
    }

    private void requireHuman(String actorUserId) {
        var user = actorUserId == null ? null : userStore.get(actorUserId).orElse(null);
        if (user != null && "api".equals(user.userType)) {
            throw new ForbiddenException("api users cannot manage skill namespaces");
        }
    }

    private void requireOwnerOrAdmin(String actorUserId, SkillDefinition entity) {
        if (actorUserId != null && actorUserId.equals(entity.userId)) return;
        var actor = actorUserId == null ? null : userStore.get(actorUserId).orElse(null);
        if (actor != null && "admin".equals(actor.role) && !"api".equals(actor.userType)) return;
        throw new ForbiddenException("only the skill owner or a human platform admin can transfer this skill");
    }

    private void requireTransferable(SkillDefinition entity) {
        if (SkillNamespaces.BUILTIN.equals(entity.namespace) || "system".equals(entity.userId)) {
            throw new BadRequestException("built-in skills cannot be transferred", "SKILL_TRANSFER_PROTECTED_BUILTIN");
        }
        if (entity.sourceType != SkillSourceType.UPLOAD) {
            throw new BadRequestException("only uploaded skills can be transferred", "SKILL_TRANSFER_UNSUPPORTED_SOURCE");
        }
    }

    private RuntimeException transferFailure(String failureCode) {
        return switch (failureCode) {
            case SkillTransferResult.FAILURE_NOT_FOUND -> new NotFoundException("skill not found");
            case SkillTransferResult.FAILURE_STALE_REVISION -> new ConflictException(
                "the skill changed since it was loaded; refresh and retry", "SKILL_STALE_REVISION");
            case SkillTransferResult.FAILURE_ALIAS_CONFLICT -> new ConflictException(
                "target skill name is reserved by another skill's transfer alias", "SKILL_ALIAS_CONFLICT");
            default -> new ConflictException("target skill name is already used in that namespace",
                "SKILL_QUALIFIED_NAME_CONFLICT");
        };
    }

    private void invalidateCatalog() {
        try {
            skillService.invalidateCatalogCache();
        } catch (RuntimeException e) {
            LOGGER.warn("failed to invalidate skill catalog after namespace transfer: {}", e.getMessage());
        }
    }

    private void auditTransfer(String actorUserId, SkillTransferResult result, String reason) {
        var entity = result.skill();
        LOGGER.info("skill namespace transferred, actorUserId={}, skillId={}, fromNamespace={}, toNamespace={},"
                + " fromQualifiedName={}, toQualifiedName={}, revision={}, digest={}, aliasCreated={}, reason={}",
            actorUserId, entity.id, result.fromNamespace(), entity.namespace, result.fromQualifiedName(),
            entity.qualifiedName, entity.revision, entity.digest, result.aliasCreated(), reason);
        ActionLogContext.put("audit_event", "skill_namespace_transfer");
        ActionLogContext.put("audit_actor_user_id", actorUserId);
        ActionLogContext.put("audit_skill_id", entity.id);
        ActionLogContext.put("audit_from_namespace", result.fromNamespace());
        ActionLogContext.put("audit_to_namespace", entity.namespace);
        ActionLogContext.put("audit_from_qualified_name", result.fromQualifiedName());
        ActionLogContext.put("audit_to_qualified_name", entity.qualifiedName);
        ActionLogContext.put("audit_skill_owner_user_id", entity.userId);
        ActionLogContext.put("audit_updated_by", entity.updatedBy);
        ActionLogContext.put("audit_revision", String.valueOf(entity.revision));
        ActionLogContext.put("audit_digest", entity.digest);
        ActionLogContext.put("audit_reason", reason == null ? "" : reason);
        ActionLogContext.put("audit_alias_created", String.valueOf(result.aliasCreated()));
    }

    private List<String> exemptionWarnings(String oldQualifiedName, SkillDefinition entity) {
        if (policyService == null || oldQualifiedName == null) return List.of();
        try {
            var policy = policyService.findActive(SkillTiers.resolve(entity).scope()).orElse(null);
            if (policy == null || !policy.exemptions().contains(oldQualifiedName)) return List.of();
            var warnings = new ArrayList<String>();
            warnings.add(EXEMPTION_WARNING.formatted(oldQualifiedName));
            return warnings;
        } catch (RuntimeException e) {
            LOGGER.warn("failed to inspect skill quality exemptions after transfer, skillId={}: {}", entity.id, e.getMessage());
            return List.of();
        }
    }

    private String requireValidNamespace(String raw) {
        var name = raw == null ? "" : raw.trim();
        if (!SkillNamespaces.isValidName(name)) {
            throw new BadRequestException("invalid skill namespace name: " + name, "INVALID_SKILL_NAMESPACE");
        }
        return name;
    }

    private String normalizedDescription(String raw) {
        if (raw == null) return null;
        var description = raw.trim();
        if (description.isEmpty()) return null;
        if (description.length() > MAX_DESCRIPTION_LENGTH) {
            throw new BadRequestException("namespace description exceeds " + MAX_DESCRIPTION_LENGTH + " characters");
        }
        return description;
    }

    private String normalizedReason(String raw) {
        if (raw == null) return null;
        var reason = raw.trim();
        if (reason.isEmpty()) return null;
        if (reason.length() > MAX_REASON_LENGTH) {
            throw new BadRequestException("transfer reason exceeds " + MAX_REASON_LENGTH + " characters");
        }
        return reason;
    }
}
