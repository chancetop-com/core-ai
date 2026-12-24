package ai.core.server.session.context;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public class PgSessionLlmMessageRow {
    @Column(name = "id")
    public String id;

    @Column(name = "session_id")
    public String sessionId;

    @Column(name = "turn_id")
    public String turnId;

    @Column(name = "seq")
    public Long seq;

    @Column(name = "role")
    public String role;

    @Column(name = "schema_version")
    public Integer schemaVersion;

    @Column(name = "payload_json")
    public String payloadJson;

    @Column(name = "blob_ref")
    public String blobRef;

    @Column(name = "inherited")
    public Boolean inherited;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;
}
