package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public class KnowledgeMemberView {
    @Property(name = "user_id")
    public String userId;

    @Property(name = "role")
    public String role;

    @Property(name = "created_by")
    public String createdBy;

    @Property(name = "created_at")
    public ZonedDateTime createdAt;
}
