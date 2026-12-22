package ai.core.server.run;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author Lim Chen
 */
public class PgAgentRunIdempotencyRow {
    @Column(name = "id")
    public String id;

    @Column(name = "caller_user_id")
    public String callerUserId;

    @Column(name = "agent_id")
    public String agentId;

    @Column(name = "idempotency_key")
    public String idempotencyKey;

    @Column(name = "payload_hash")
    public String payloadHash;

    @Column(name = "run_id")
    public String runId;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;

    @Column(name = "expires_at")
    public ZonedDateTime expiresAt;
}
