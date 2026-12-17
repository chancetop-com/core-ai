package ai.core.api.server.skill;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * @author core-ai
 */
public class TransferSkillNamespaceRequest {
    @NotNull
    @Property(name = "target_namespace")
    public String targetNamespace;

    @Property(name = "reason")
    public String reason;

    @Property(name = "create_alias")
    public Boolean createAlias;

    @Property(name = "expected_revision")
    public Integer expectedRevision;
}
