package ai.core.server.domain;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * @author Xander
 */
public class ChatSession {
    // same value as in-memory session id
    public String id;

    public String userId;

    public String agentId;

    // chat | test | api | a2a | scheduled — distinguishes where the session was initiated
    public String source;

    // set only when source=scheduled
    public String scheduleId;

    // set only when source=api
    public String apiKeyId;

    // derived from first user message, truncated; editable later
    public String title;

    public Long messageCount;

    public ZonedDateTime createdAt;

    public ZonedDateTime lastMessageAt;

    public List<AgentRunArtifact> artifacts;

    public List<ToolRef> loadedTools;

    public List<String> loadedSkillIds;

    public List<String> loadedSubAgentIds;

    // dataset config snapshot applied when the session was created
    public List<AgentDatasetConfig> datasetConfig;

    public List<AgentKnowledgeConfig> knowledgeConfig;

    // opt-in per session (chat header switch): notify the owner on their channel when a turn
    // of this session takes longer than their configured threshold
    public Boolean notifyOnComplete;

    // set when the session belongs to an agent version comparison test; secondary ("b") sessions are
    // hidden from the session list and only reachable through the merged comparison view
    public String comparisonId;

    public String comparisonVariant;

    /** both sessions of one tester's comparison pair share this id */
    public String comparisonPairId;

    // durable environment this session writes to; fixed at creation, never re-resolved from the
    // agent's current default workspace
    public String workspaceId;

    public Long workspaceGeneration;

    public ZonedDateTime deletedAt;
}
