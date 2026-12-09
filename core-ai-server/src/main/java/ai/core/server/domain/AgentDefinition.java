package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * @author stephen
 */
public class AgentDefinition {
    public String id;

    @NotNull
    public String userId;

    @NotNull
    public String name;

    public String nameKey;

    public String description;

    /** Catalog-visible metadata frozen by the last publish; null for drafts and pre-snapshot records. */
    public String publishedName;

    public String publishedDescription;

    public String metadataHash;

    /** Monotonic CAS revision; every write path bumps it with a conditional update. Null means legacy 0. */
    public Integer definitionRevision;

    /**
     * Short-lived lease held while a writer replaces the document. Mongo has no conditional replace; the
     * lease plus {@link #lastWriteToken} verification is the equivalent single-document CAS there.
     */
    public String writeLeaseToken;

    public ZonedDateTime writeLeaseExpiresAt;

    public String lastWriteToken;

    public AgentQualityReceipt qualityReceipt;

    public String systemPrompt;

    public String model;

    public String multiModalModel;

    public Boolean preferCaptionPath;

    public Double temperature;

    public String thinkingEffort;

    public Integer maxTurns;

    public Integer timeoutSeconds;

    public List<ToolRef> tools;

    public List<String> skillIds;

    public List<String> subAgentIds;

    public String inputTemplate;

    public Map<String, String> variables;

    public String systemPromptId;

    public Boolean systemDefault;

    public String systemSeedVersion;

    public Boolean enableMemory;

    @NotNull
    public DefinitionType type;

    public String responseSchema;

    @NotNull
    public AgentStatus status;

    public AgentPublishedConfig publishedConfig;

    public AgentSandboxConfig sandboxConfig;

    public List<AgentDatasetConfig> datasetConfig;

    public List<AgentKnowledgeConfig> knowledgeConfig;

    public String forkedFrom;

    public ZonedDateTime forkedAt;

    public ZonedDateTime publishedAt;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime updatedAt;

    public String updatedBy;
}
