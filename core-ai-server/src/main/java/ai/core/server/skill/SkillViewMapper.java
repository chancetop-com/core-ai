package ai.core.server.skill;

import ai.core.api.server.skill.SkillDefinitionView;
import ai.core.api.server.skill.SkillRuntimeRequirementView;
import ai.core.api.server.skill.SkillSdkCapabilityView;
import ai.core.server.domain.SkillDefinition;
import ai.core.server.user.UserStore;
import ai.core.skill.SkillSdkCapabilityManifest;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared projection from SkillDefinition entity to SkillDefinitionView DTO.
 *
 * @author stephen
 */
public final class SkillViewMapper {
    public static SkillDefinitionView toView(SkillDefinition entity) {
        return toView(entity, null);
    }

    public static SkillDefinitionView toView(SkillDefinition entity, UserStore userStore) {
        var view = new SkillDefinitionView();
        view.id = entity.id;
        view.namespace = entity.namespace;
        view.name = entity.name;
        view.qualifiedName = entity.qualifiedName;
        view.description = entity.description;
        view.sourceType = entity.sourceType.name();
        view.tier = SkillTiers.toView(SkillTiers.resolve(entity));
        view.allowedTools = entity.allowedTools;
        view.uiEvents = entity.uiEvents;
        var manifest = SkillSdkCapabilityManifest.parse(entity.allowedTools, entity.metadata);
        view.sdkCapabilitiesVersion = manifest.enabled() ? manifest.contractVersion() : null;
        view.sdkCapabilities = sdkCapabilities(manifest);
        var runtime = SkillRuntimeRequirements.analyze(entity.allowedTools);
        view.runtimeRequirements = runtimeRequirements(runtime.requirements());
        view.runtimeSuggestedRefs = runtime.suggestedRefs();
        view.metadata = entity.metadata;
        view.version = entity.version;
        view.digest = entity.digest;
        if (entity.repoConfig != null) {
            view.lastSyncStatus = entity.repoConfig.lastSyncStatus;
            view.lastRejectedCommitHash = entity.repoConfig.lastRejectedCommitHash;
            view.lastSyncError = entity.repoConfig.lastSyncError;
        }
        view.userId = entity.userId;
        view.updatedBy = displayName(userStore, lastModifiedBy(entity));
        view.revision = entity.revision;
        view.createdAt = entity.createdAt;
        view.updatedAt = entity.updatedAt;
        return view;
    }

    public static String lastModifiedBy(SkillDefinition entity) {
        return entity.updatedBy != null && !entity.updatedBy.isBlank() ? entity.updatedBy : entity.userId;
    }

    private static String displayName(UserStore userStore, String userId) {
        if (userId == null) return null;
        if (userStore == null) return userId;
        return userStore.get(userId).map(user -> user.name).orElse(userId);
    }

    private static List<SkillSdkCapabilityView> sdkCapabilities(SkillSdkCapabilityManifest manifest) {
        if (!manifest.enabled()) return List.of();
        var views = new ArrayList<SkillSdkCapabilityView>(
            manifest.entries().size() + manifest.unsupported().size());
        for (var entry : manifest.entries()) {
            views.add(sdkCapability(entry));
        }
        for (var entry : manifest.unsupported()) {
            views.add(sdkCapability(entry));
        }
        return views;
    }

    private static List<SkillRuntimeRequirementView> runtimeRequirements(
            List<SkillRuntimeRequirements.Requirement> requirements) {
        var views = new ArrayList<SkillRuntimeRequirementView>(requirements.size());
        for (var requirement : requirements) {
            var view = new SkillRuntimeRequirementView();
            view.tool = requirement.tool();
            view.satisfiedBy = requirement.satisfiedBy();
            views.add(view);
        }
        return views;
    }

    private static SkillSdkCapabilityView sdkCapability(SkillSdkCapabilityManifest.Entry entry) {
        var view = new SkillSdkCapabilityView();
        view.kind = entry.kind();
        view.path = entry.displayPath();
        view.raw = entry.raw();
        view.supported = entry.supported();
        return view;
    }

    private SkillViewMapper() {
    }
}
