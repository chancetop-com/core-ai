package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * @author xander
 */
public class KnowledgeBaseView {
    @Property(name = "id")
    public String id;

    @Property(name = "name")
    public String name;

    @Property(name = "description")
    public String description;

    @Property(name = "owner_user_id")
    public String ownerUserId;

    @Property(name = "visibility")
    public String visibility;

    @Property(name = "allow_cli_access")
    public Boolean allowCliAccess;

    @Property(name = "pinned_budget")
    public Integer pinnedBudget;

    @Property(name = "default_stale_days")
    public Integer defaultStaleDays;

    @Property(name = "status")
    public String status;

    @Property(name = "my_role")
    public String myRole;

    @Property(name = "pinned_paths")
    public List<String> pinnedPaths;

    @Property(name = "created_at")
    public ZonedDateTime createdAt;

    @Property(name = "updated_at")
    public ZonedDateTime updatedAt;
}
