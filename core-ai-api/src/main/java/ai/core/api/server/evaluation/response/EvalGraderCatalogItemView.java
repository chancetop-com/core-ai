package ai.core.api.server.evaluation.response;

import core.framework.api.json.Property;

import java.util.List;

/**
 * @author stephen
 */
public class EvalGraderCatalogItemView {
    @Property(name = "kind")
    public String kind;

    @Property(name = "category")
    public String category;

    @Property(name = "description")
    public String description;

    @Property(name = "default_mode")
    public String defaultMode;

    @Property(name = "default_config_json")
    public String defaultConfigJson;

    @Property(name = "config_fields")
    public List<EvalGraderConfigFieldView> configFields;
}
