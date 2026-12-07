package ai.core.server.sandbox;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public class PgSandboxBindingDetailRow {
    @Column(name = "session_id")
    public String sessionId;

    @Column(name = "sandbox_id")
    public String sandboxId;

    @Column(name = "updated_at")
    public ZonedDateTime updatedAt;
}
