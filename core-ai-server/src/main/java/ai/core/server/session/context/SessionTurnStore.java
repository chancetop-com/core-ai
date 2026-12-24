package ai.core.server.session.context;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Store for session turn boundaries and commit statuses.
 *
 * @author xander
 */
public interface SessionTurnStore {
    void insert(SessionTurnRecord turn);

    void markCompleted(String sessionId, String turnId, TurnCompletion completion);

    void markTerminal(String sessionId, String turnId, String status, ZonedDateTime completedAt);

    void markRewound(String sessionId, String turnId);

    long nextTurnSeq(String sessionId);

    List<SessionTurnRecord> listBySession(String sessionId);

    Optional<SessionTurnRecord> findByDisplayAgentSeq(String sessionId, long displayAgentSeq);

    boolean hasAnyTurns(String sessionId);

    void deleteBySession(String sessionId);

    default void runInTransaction(Runnable work) {
        work.run();
    }

    record TurnCompletion(String displayUserSeqsJson, long displayAgentSeq, Long firstLlmSeq,
                          long lastLlmSeq, ZonedDateTime completedAt) {
    }
}
