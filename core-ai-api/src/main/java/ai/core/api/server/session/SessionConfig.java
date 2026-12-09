package ai.core.api.server.session;

import ai.core.api.server.agent.AgentKnowledgeConfigView;
import core.framework.api.json.Property;

import java.util.List;

/**
 * @author stephen
 */
public class SessionConfig {
    @Property(name = "model")
    public String model;

    @Property(name = "multiModalModel")
    public String multiModalModel;

    @Property(name = "preferCaptionPath")
    public Boolean preferCaptionPath;

    @Property(name = "temperature")
    public Double temperature;

    @Property(name = "reasoningEffort")
    public String reasoningEffort;

    @Property(name = "systemPrompt")
    public String systemPrompt;

    @Property(name = "maxTurns")
    public Integer maxTurns;

    @Property(name = "autoApproveAll")
    public Boolean autoApproveAll;

    @Property(name = "workingDirectory")
    public String workingDirectory;

    @Property(name = "mcpServers")
    public List<String> mcpServers;

    @Property(name = "datasetId")
    public String datasetId;

    @Property(name = "datasetConfigs")
    public List<DatasetConfigEntry> datasetConfigs;

    @Property(name = "knowledgeBaseIds")
    public List<String> knowledgeBaseIds;

    @Property(name = "knowledgeConfig")
    public List<AgentKnowledgeConfigView> knowledgeConfig;

    @Property(name = "channelType")
    public String channelType;
}
