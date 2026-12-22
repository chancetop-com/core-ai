package ai.core.api.server.agent;

import ai.core.api.server.session.IdName;
import ai.core.api.server.tool.ToolRefView;
import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * @author stephen
 */
public class AgentDefinitionView {
    @NotNull
    @Property(name = "id")
    public String id;

    @NotNull
    @Property(name = "name")
    public String name;

    @Property(name = "description")
    public String description;

    @Property(name = "display_name")
    public String displayName;

    @Property(name = "system_prompt")
    public String systemPrompt;

    @Property(name = "system_prompt_id")
    public String systemPromptId;

    @Property(name = "model")
    public String model;

    @Property(name = "multi_modal_model")
    public String multiModalModel;

    @Property(name = "prefer_caption_path")
    public Boolean preferCaptionPath;

    @Property(name = "temperature")
    public Double temperature;

    @Property(name = "thinking_effort")
    public String thinkingEffort;

    @Property(name = "max_turns")
    public Integer maxTurns;

    @Property(name = "timeout_seconds")
    public Integer timeoutSeconds;

    @Property(name = "tools")
    public List<ToolRefView> tools;

    @Property(name = "input_template")
    public String inputTemplate;

    @Property(name = "variables")
    public Map<String, String> variables;

    @Property(name = "system_default")
    public Boolean systemDefault;

    @Property(name = "enable_memory")
    public Boolean enableMemory;

    @Property(name = "type")
    public String type;

    @Property(name = "response_schema")
    public String responseSchema;

    @Property(name = "response_schema_strict")
    public Boolean responseSchemaStrict;

    @Property(name = "outcome_guard")
    public AgentOutcomeGuardConfigView outcomeGuard;

    @Property(name = "budget_config")
    public AgentBudgetConfigView budgetConfig;

    @Property(name = "doom_loop_config")
    public AgentDoomLoopConfigView doomLoopConfig;

    @Property(name = "decide_fail_closed")
    public Boolean decideFailClosed;

    @Property(name = "created_by")
    public String createdBy;

    @Property(name = "subagent_ids")
    public List<String> subAgentIds;

    @Property(name = "subagent_dispatch_ids")
    public List<String> subAgentDispatchIds;

    @Property(name = "skill_ids")
    public List<String> skillIds;

    @Property(name = "sub_agents")
    public List<IdName> subAgents;

    @Property(name = "skills")
    public List<IdName> skills;

    @Property(name = "status")
    public String status;

    @Property(name = "definition_revision")
    public Integer definitionRevision;

    /**
     * True when the editable draft has moved past the published snapshot. Scheduled and triggered runs read
     * the published config, so they keep running the older values until the draft is published again.
     */
    @Property(name = "has_unpublished_changes")
    public Boolean hasUnpublishedChanges;

    /** Definition revision the published snapshot was frozen at; null when the agent was never published. */
    @Property(name = "published_definition_revision")
    public Integer publishedDefinitionRevision;

    /** Detail views only: draft fields that differ from the published snapshot; null on summary/picker views. */
    @Property(name = "unpublished_fields")
    public List<String> unpublishedFields;

    /** Catalog-visible metadata of the current publish; equal to the editable values until the next publish. */
    @Property(name = "published_name")
    public String publishedName;

    @Property(name = "published_description")
    public String publishedDescription;

    @Property(name = "published_display_name")
    public String publishedDisplayName;

    @Property(name = "quality")
    public AgentQualityReceiptView quality;

    /** Derived at read time; null on summary/picker/favorites views. */
    @Property(name = "health")
    public AgentHealthView health;

    @Property(name = "forked_from")
    public String forkedFrom;

    @Property(name = "forked_at")
    public ZonedDateTime forkedAt;

    @Property(name = "published_at")
    public ZonedDateTime publishedAt;

    @Property(name = "created_at")
    public ZonedDateTime createdAt;

    @Property(name = "updated_at")
    public ZonedDateTime updatedAt;

    @Property(name = "updated_by")
    public String updatedBy;

    @Property(name = "sandbox_config")
    public SandboxConfigView sandboxConfig;

    @Property(name = "dataset_config")
    public List<AgentDatasetConfigView> datasetConfig;

    @Property(name = "knowledge_config")
    public List<AgentKnowledgeConfigView> knowledgeConfig;

    @Property(name = "favorite")
    public Boolean favorite;
}
