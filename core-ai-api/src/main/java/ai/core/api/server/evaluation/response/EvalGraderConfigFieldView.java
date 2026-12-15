package ai.core.api.server.evaluation.response;

import core.framework.api.json.Property;

/**
 * @author stephen
 */
public class EvalGraderConfigFieldView {
    @Property(name = "name")
    public String name;

    @Property(name = "type")
    public String type;

    @Property(name = "required")
    public Boolean required;

    @Property(name = "default_value")
    public String defaultValue;

    @Property(name = "description")
    public String description;
}
