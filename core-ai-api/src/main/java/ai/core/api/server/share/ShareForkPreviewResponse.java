package ai.core.api.server.share;

import core.framework.api.json.Property;

/**
 * Authenticated preview of whether a shared session can be forked by the signed-in caller
 * and whether the caller can use the source agent directly.
 *
 * @author xander
 */
public class ShareForkPreviewResponse {
    @Property(name = "forkable")
    public Boolean forkable;

    @Property(name = "source_agent_accessible")
    public Boolean sourceAgentAccessible;

    @Property(name = "source_agent_id")
    public String sourceAgentId;

    @Property(name = "source_agent_name")
    public String sourceAgentName;

    @Property(name = "estimated_tokens")
    public Long estimatedTokens;

    @Property(name = "max_message_seq")
    public Long maxMessageSeq;

    @Property(name = "message_count")
    public Long messageCount;
}
