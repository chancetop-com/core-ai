package ai.core.api.server.session;

import ai.core.api.server.agent.AgentKnowledgeConfigView;
import ai.core.api.server.approval.PendingApprovalView;
import ai.core.api.server.tool.ToolRefView;
import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.util.List;

/**
 * @author stephen
 */
public class SessionInfo {
    @NotNull
    @Property(name = "id")
    public String id;

    @Property(name = "agent_id")
    public String agentId;

    @Property(name = "loaded_tools")
    public List<ToolRefView> loadedTools;

    @Property(name = "loaded_skill_ids")
    public List<String> loadedSkillIds;

    @Property(name = "loaded_sub_agent_ids")
    public List<String> loadedSubAgentIds;

    @Property(name = "dataset_config")
    public List<DatasetConfigEntry> datasetConfig;

    @Property(name = "knowledge_config")
    public List<AgentKnowledgeConfigView> knowledgeConfig;

    /** durable workspace this session is bound to; null when the session runs in an ephemeral sandbox */
    @Property(name = "workspace_id")
    public String workspaceId;

    @Property(name = "forked_from_session_id")
    public String forkedFromSessionId;

    @Property(name = "forked_from_message_seq")
    public Long forkedFromMessageSeq;

    @Property(name = "detached_no_tools")
    public Boolean detachedNoTools;

    @Property(name = "pending_approval")
    public PendingApprovalView pendingApproval;
}
