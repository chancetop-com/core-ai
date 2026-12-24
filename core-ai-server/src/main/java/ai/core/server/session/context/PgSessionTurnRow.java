package ai.core.server.session.context;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public class PgSessionTurnRow {
    @Column(name = "id")
    public String id;

    @Column(name = "session_id")
    public String sessionId;

    @Column(name = "turn_seq")
    public Long turnSeq;

    @Column(name = "status")
    public String status;

    @Column(name = "display_user_seqs_json")
    public String displayUserSeqsJson;

    @Column(name = "display_agent_seq")
    public Long displayAgentSeq;

    @Column(name = "first_llm_seq")
    public Long firstLlmSeq;

    @Column(name = "last_llm_seq")
    public Long lastLlmSeq;

    @Column(name = "rewound")
    public Boolean rewound;

    @Column(name = "is_legacy_baseline")
    public Boolean isLegacyBaseline;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;

    @Column(name = "completed_at")
    public ZonedDateTime completedAt;
}
