package ai.core.api.server.share;

import core.framework.api.json.Property;

/**
 * Request body for forking a shared session into the signed-in receiver's own account.
 *
 * @author xander
 */
public class ForkSharedSessionRequest {
    @Property(name = "up_to_message_seq")
    public Long upToMessageSeq;

    @Property(name = "target_agent_id")
    public String targetAgentId;

    @Property(name = "detach_agent")
    public Boolean detachAgent;

    @Property(name = "title")
    public String title;
}
