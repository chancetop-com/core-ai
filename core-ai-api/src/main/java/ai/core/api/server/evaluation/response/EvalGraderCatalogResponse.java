package ai.core.api.server.evaluation.response;

import core.framework.api.json.Property;

import java.util.List;

/**
 * @author stephen
 */
public class EvalGraderCatalogResponse {
    @Property(name = "graders")
    public List<EvalGraderCatalogItemView> graders;
}
