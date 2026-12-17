package ai.core.server.skill;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author core-ai
 */
public class PgSkillNamespaceTransferRow {
    @Column(name = "id")
    public String id;

    @Column(name = "skill_id")
    public String skillId;

    @Column(name = "from_namespace")
    public String fromNamespace;

    @Column(name = "to_namespace")
    public String toNamespace;

    @Column(name = "from_qualified_name")
    public String fromQualifiedName;

    @Column(name = "to_qualified_name")
    public String toQualifiedName;

    @Column(name = "from_user_id")
    public String fromUserId;

    @Column(name = "actor_user_id")
    public String actorUserId;

    @Column(name = "reason")
    public String reason;

    @Column(name = "alias_created")
    public Boolean aliasCreated;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;
}
