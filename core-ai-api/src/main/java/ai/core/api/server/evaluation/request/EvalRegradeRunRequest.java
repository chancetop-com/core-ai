package ai.core.api.server.evaluation.request;

import core.framework.api.json.Property;

/**
 * @author stephen
 */
public class EvalRegradeRunRequest {
    @Property(name = "grader_suite_id")
    public String graderSuiteId;

    @Property(name = "request_key")
    public String requestKey;

    @Property(name = "experiment_label")
    public String experimentLabel;
}
