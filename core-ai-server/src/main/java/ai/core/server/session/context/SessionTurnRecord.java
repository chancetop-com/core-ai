package ai.core.server.session.context;

import ai.core.session.context.SessionContextTurn;

import java.time.ZonedDateTime;

/**
 * Persistent turn boundary record for a server chat session.
 *
 * @author xander
 */
public class SessionTurnRecord {
    public String id;
    public String sessionId;
    public Long turnSeq;
    public String status;
    public String displayUserSeqsJson;
    public Long displayAgentSeq;
    public Long firstLlmSeq;
    public Long lastLlmSeq;
    public Boolean rewound = Boolean.FALSE;
    public Boolean isLegacyBaseline = Boolean.FALSE;
    public ZonedDateTime createdAt;
    public ZonedDateTime completedAt;

    public SessionContextTurn toContextTurn() {
        return new SessionContextTurn(
                id,
                turnSeq == null ? 0L : turnSeq,
                status,
                Boolean.TRUE.equals(rewound),
                firstLlmSeq,
                lastLlmSeq,
                Boolean.TRUE.equals(isLegacyBaseline)
        );
    }
}
