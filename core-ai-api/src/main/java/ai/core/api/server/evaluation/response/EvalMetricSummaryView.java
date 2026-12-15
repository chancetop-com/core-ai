package ai.core.api.server.evaluation.response;

import core.framework.api.json.Property;

/**
 * @author stephen
 */
public class EvalMetricSummaryView {
    @Property(name = "name")
    public String name;

    @Property(name = "mean")
    public Double mean;

    @Property(name = "count")
    public Integer count;
}
