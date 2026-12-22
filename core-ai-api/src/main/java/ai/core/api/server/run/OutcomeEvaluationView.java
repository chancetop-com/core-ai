package ai.core.api.server.run;

import ai.core.api.server.agent.OutcomeGraderModeView;

import core.framework.api.json.Property;

import java.util.List;
import java.util.Map;

/**
 * @author Lim Chen
 */
public class OutcomeEvaluationView {
    @Property(name = "status")
    public OutcomeGuardStatusView status;

    @Property(name = "schema_valid")
    public Boolean schemaValid;

    @Property(name = "native_response_format_degraded")
    public Boolean nativeResponseFormatDegraded;

    @Property(name = "evidence_truncated")
    public Boolean evidenceTruncated;

    @Property(name = "iterations_used")
    public Integer iterationsUsed;

    @Property(name = "grader_mode")
    public OutcomeGraderModeView graderMode;

    @Property(name = "probe_scores")
    public Map<String, Double> probeScores;

    @Property(name = "failed_criteria")
    public List<String> failedCriteria;

    @Property(name = "grader_degraded")
    public Boolean graderDegraded;

    @Property(name = "error_message")
    public String errorMessage;
}
