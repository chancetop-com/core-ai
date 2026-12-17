package ai.core.api.server.skill;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.util.List;

/**
 * @author core-ai
 */
public class TransferSkillNamespaceResponse {
    @NotNull
    @Property(name = "skill")
    public SkillDefinitionView skill;

    @NotNull
    @Property(name = "from_namespace")
    public String fromNamespace;

    @NotNull
    @Property(name = "to_namespace")
    public String toNamespace;

    @NotNull
    @Property(name = "alias_created")
    public Boolean aliasCreated;

    @Property(name = "warnings")
    public List<String> warnings;
}
