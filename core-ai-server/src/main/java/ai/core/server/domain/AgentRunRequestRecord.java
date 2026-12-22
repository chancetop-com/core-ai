package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * @author Lim Chen
 */
public class AgentRunRequestRecord {
    public String id;

    public String callerUserId;

    public String agentId;

    public String idempotencyKey;

    public String payloadHash;

    public String runId;

    public ZonedDateTime createdAt;

    public ZonedDateTime expiresAt;
}
