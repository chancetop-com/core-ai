package ai.core.api.server.agent;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * Knowledge space binding on an agent or chat session.
 *
 * @author xander
 */
public class AgentKnowledgeConfigView {
    @NotNull
    @Property(name = "knowledge_base_id")
    public String knowledgeBaseId;

    @NotNull
    @Property(name = "allow_propose")
    public Boolean allowPropose = Boolean.FALSE;
}
