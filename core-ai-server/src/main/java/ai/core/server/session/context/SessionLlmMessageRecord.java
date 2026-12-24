package ai.core.server.session.context;

import ai.core.llm.domain.RoleType;
import ai.core.session.context.SessionContextMessage;

import java.time.ZonedDateTime;

/**
 * Persistent immutable LLM context message record for a server chat session.
 *
 * @author xander
 */
public class SessionLlmMessageRecord {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public String id;
    public String sessionId;
    public String turnId;
    public Long seq;
    public RoleType role;
    public Integer schemaVersion = CURRENT_SCHEMA_VERSION;
    public String payloadJson;
    public String blobRef;
    public Boolean inherited = Boolean.FALSE;
    public ZonedDateTime createdAt;

    public SessionContextMessage toContextMessage() {
        return new SessionContextMessage(
                id,
                turnId,
                seq == null ? 0L : seq,
                role,
                payloadJson,
                blobRef,
                Boolean.TRUE.equals(inherited)
        );
    }
}
