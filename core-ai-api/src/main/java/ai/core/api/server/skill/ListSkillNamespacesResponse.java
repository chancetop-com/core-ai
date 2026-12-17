package ai.core.api.server.skill;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.util.List;

/**
 * @author core-ai
 */
public class ListSkillNamespacesResponse {
    @NotNull
    @Property(name = "namespaces")
    public List<SkillNamespaceView> namespaces;
}
