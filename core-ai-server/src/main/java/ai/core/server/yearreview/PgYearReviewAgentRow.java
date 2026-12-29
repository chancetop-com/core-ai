package ai.core.server.yearreview;

import core.framework.db.Column;

/**
 * @author Xander
 */
public class PgYearReviewAgentRow {
    @Column(name = "agent_id")
    public String agentId;

    @Column(name = "conversations")
    public Long conversations;

    @Column(name = "messages")
    public Long messages;
}
