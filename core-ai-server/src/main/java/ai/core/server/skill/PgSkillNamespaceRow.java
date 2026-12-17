package ai.core.server.skill;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author core-ai
 */
public class PgSkillNamespaceRow {
    @Column(name = "name")
    public String name;

    @Column(name = "description")
    public String description;

    @Column(name = "created_by")
    public String createdBy;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;
}
