package ai.core.server.domain;

import java.util.List;
import java.util.Map;

/**
 * @author stephen
 */
public class AgentPublishedConfig {
    public String systemPrompt;

    public String systemPromptId;

    public String model;

    public String multiModalModel;

    public Boolean preferCaptionPath;

    public Double temperature;

    public String thinkingEffort;

    public Integer maxTurns;

    public Integer timeoutSeconds;

    public List<ToolRef> tools;

    public List<String> skillIds;

    /**
     * Positive provenance that every {@link #skillIds} entry was authorized for the publisher.
     * Nullable by design so pre-validation published records and workflow snapshots fail closed.
     */
    public Integer skillValidationVersion;

    public List<String> subAgentIds;

    public List<String> subAgentDispatchIds;

    public String inputTemplate;

    public Map<String, String> variables;

    public String responseSchema;

    public Boolean responseSchemaStrict;

    public AgentOutcomeGuardConfig outcomeGuard;

    public AgentBudgetConfig budgetConfig;

    public AgentDoomLoopConfig doomLoopConfig;

    public Boolean decideFailClosed;

    public Boolean enableMemory;

    public AgentSandboxConfig sandboxConfig;

    public List<AgentDatasetConfig> datasetConfig;

    public List<AgentKnowledgeConfig> knowledgeConfig;
}
