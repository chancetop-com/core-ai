package ai.core.server.session.context;

import java.util.List;

/**
 * Append-only store for structured LLM context messages of a session.
 *
 * @author xander
 */
public interface SessionLlmMessageStore {
    void insert(SessionLlmMessageRecord record);

    void insertBatch(List<SessionLlmMessageRecord> records);

    long nextSeq(String sessionId);

    List<SessionLlmMessageRecord> listBySession(String sessionId);

    void deleteBySession(String sessionId);
}
