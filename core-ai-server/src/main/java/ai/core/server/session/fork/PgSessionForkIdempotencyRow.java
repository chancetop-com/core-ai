package ai.core.server.session.fork;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * Database row mapping for {@code app.session_fork_idempotency}.
 *
 * @author xander
 */
public class PgSessionForkIdempotencyRow {
    @Column(name = "user_id")
    public String userId;

    @Column(name = "source_session_id")
    public String sourceSessionId;

    @Column(name = "idempotency_key")
    public String idempotencyKey;

    @Column(name = "request_hash")
    public String requestHash;

    @Column(name = "child_session_id")
    public String childSessionId;

    @Column(name = "response_json")
    public String responseJson;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;
}
