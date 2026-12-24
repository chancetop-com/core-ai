package ai.core.server.session.context;

import ai.core.session.context.SessionContextView;

import java.time.ZonedDateTime;

/**
 * Persistent compression/compaction view record for a server chat session.
 *
 * @author xander
 */
public class SessionContextViewRecord {
    public String id;
    public String sessionId;
    public Long viewSeq;
    public String afterTurnId;
    public Long afterLlmSeq;
    public String viewType;
    public String syntheticMessagesJson;
    public String keptMessageIdsJson;
    public Boolean invalidatedByRewind = Boolean.FALSE;
    public ZonedDateTime createdAt;

    public SessionContextView toContextView() {
        return new SessionContextView(
                id,
                viewSeq == null ? 0L : viewSeq,
                afterTurnId,
                afterLlmSeq == null ? 0L : afterLlmSeq,
                viewType,
                syntheticMessagesJson,
                keptMessageIdsJson,
                Boolean.TRUE.equals(invalidatedByRewind)
        );
    }
}
