package ai.core.server.knowledge.store;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public class PgKnowledgeBaseRow {
    @Column(name = "id")
    public String id;

    @Column(name = "name")
    public String name;

    @Column(name = "description")
    public String description;

    @Column(name = "owner_user_id")
    public String ownerUserId;

    @Column(name = "visibility")
    public String visibility;

    @Column(name = "allow_cli_access")
    public Boolean allowCliAccess;

    @Column(name = "pinned_budget")
    public Integer pinnedBudget;

    @Column(name = "default_stale_days")
    public Integer defaultStaleDays;

    @Column(name = "status")
    public String status;

    @Column(name = "member_role")
    public String memberRole;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;

    @Column(name = "updated_at")
    public ZonedDateTime updatedAt;
}
