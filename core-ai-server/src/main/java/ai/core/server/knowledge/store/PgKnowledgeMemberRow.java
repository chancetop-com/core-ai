package ai.core.server.knowledge.store;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public class PgKnowledgeMemberRow {
    @Column(name = "kb_id")
    public String kbId;

    @Column(name = "user_id")
    public String userId;

    @Column(name = "role")
    public String role;

    @Column(name = "created_by")
    public String createdBy;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;
}
