package ai.core.api.server.skill;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * @author core-ai
 */
public class SkillNamespaceView {
    @NotNull
    @Property(name = "name")
    public String name;

    @Property(name = "description")
    public String description;

    @NotNull
    @Property(name = "created_by")
    public String createdBy;

    @NotNull
    @Property(name = "created_at")
    public ZonedDateTime createdAt;
}
