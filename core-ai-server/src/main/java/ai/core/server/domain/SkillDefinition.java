package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * @author stephen
 */
public class SkillDefinition {
    public String id;

    @NotNull
    public String namespace;

    @NotNull
    public String name;

    @NotNull
    public String qualifiedName;

    public String directoryName;

    public Integer revision;

    public SkillQualityReceipt qualityReceipt;

    public String description;

    @NotNull
    public SkillSourceType sourceType;

    public SkillTier tier;

    public String content;

    public List<String> allowedTools;

    public List<String> uiEvents;

    public Map<String, String> metadata;

    public List<SkillResource> resources;

    public SkillRepoConfig repoConfig;

    public String version;

    public String digest;

    public SkillStats stats;

    @NotNull
    public String userId;

    public String updatedBy;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime updatedAt;
}
