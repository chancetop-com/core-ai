package ai.core.server.session.context;

import java.util.List;

/**
 * Store for session compression and compaction views.
 *
 * @author xander
 */
public interface SessionContextViewStore {
    void insert(SessionContextViewRecord record);

    long nextViewSeq(String sessionId);

    List<SessionContextViewRecord> listBySession(String sessionId);

    void invalidateAfter(String sessionId, String afterTurnId, Long fromLlmSeq);

    void deleteBySession(String sessionId);
}
