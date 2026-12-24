package ai.core.api.server.skill;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * @author stephen
 */
public class SkillDefinitionView {
    @NotNull
    @Property(name = "id")
    public String id;

    @NotNull
    @Property(name = "namespace")
    public String namespace;

    @NotNull
    @Property(name = "name")
    public String name;

    @NotNull
    @Property(name = "qualified_name")
    public String qualifiedName;

    @Property(name = "description")
    public String description;

    @NotNull
    @Property(name = "source_type")
    public String sourceType;

    @Property(name = "tier")
    public SkillTierView tier;

    @Property(name = "allowed_tools")
    public List<String> allowedTools;

    @Property(name = "ui_events")
    public List<String> uiEvents;

    @Property(name = "sdk_capabilities")
    public List<SkillSdkCapabilityView> sdkCapabilities;

    @Property(name = "sdk_capabilities_version")
    public String sdkCapabilitiesVersion;

    @Property(name = "runtime_requirements")
    public List<SkillRuntimeRequirementView> runtimeRequirements;

    @Property(name = "runtime_suggested_refs")
    public List<String> runtimeSuggestedRefs;

    @Property(name = "metadata")
    public Map<String, String> metadata;

    @Property(name = "version")
    public String version;

    @Property(name = "digest")
    public String digest;

    @Property(name = "last_sync_status")
    public String lastSyncStatus;

    @Property(name = "last_rejected_commit_hash")
    public String lastRejectedCommitHash;

    @Property(name = "last_sync_error")
    public String lastSyncError;

    @NotNull
    @Property(name = "user_id")
    public String userId;

    @Property(name = "updated_by")
    public String updatedBy;

    @Property(name = "revision")
    public Integer revision;

    @Property(name = "created_at")
    public ZonedDateTime createdAt;

    @Property(name = "updated_at")
    public ZonedDateTime updatedAt;
}
