package ai.core.server.domain;

/**
 * Knowledge space binding persisted on an agent definition, published snapshot, or chat session.
 *
 * @author xander
 */
public class AgentKnowledgeConfig {
    public String knowledgeBaseId;
    public Boolean allowPropose;
}
