package ai.core.api.server.session;

import core.framework.api.json.Property;

/**
 * Request body for creating a forked session from an existing session.
 *
 * @author xander
 */
public class ForkSessionRequest {
    @Property(name = "up_to_message_seq")
    public Long upToMessageSeq;

    @Property(name = "target_agent_id")
    public String targetAgentId;

    @Property(name = "detach_agent")
    public Boolean detachAgent;

    @Property(name = "source")
    public String source;

    @Property(name = "title")
    public String title;

    @Property(name = "prompt")
    public String prompt;
}
