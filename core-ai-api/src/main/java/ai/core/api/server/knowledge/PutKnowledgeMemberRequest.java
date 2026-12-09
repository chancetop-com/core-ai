package ai.core.api.server.knowledge;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * @author xander
 */
public class PutKnowledgeMemberRequest {
    @NotNull
    @Property(name = "role")
    public String role;
}
