package ai.core.api.server.knowledge;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * @author xander
 */
public class CreateKnowledgeBaseRequest {
    @NotNull
    @Property(name = "name")
    public String name;

    @Property(name = "description")
    public String description;

    @Property(name = "visibility")
    public String visibility;

    @Property(name = "allow_cli_access")
    public Boolean allowCliAccess;

    @Property(name = "pinned_budget")
    public Integer pinnedBudget;

    @Property(name = "default_stale_days")
    public Integer defaultStaleDays;
}
