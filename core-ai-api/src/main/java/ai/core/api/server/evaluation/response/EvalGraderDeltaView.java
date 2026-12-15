package ai.core.api.server.evaluation.response;

import core.framework.api.json.Property;

/**
 * @author stephen
 */
public class EvalGraderDeltaView {
    @Property(name = "grader_id")
    public String graderId;

    @Property(name = "paired_cases")
    public Integer pairedCases;

    @Property(name = "baseline_mean_score")
    public Double baselineMeanScore;

    @Property(name = "candidate_mean_score")
    public Double candidateMeanScore;

    @Property(name = "mean_delta")
    public Double meanDelta;

    @Property(name = "ci_low")
    public Double ciLow;

    @Property(name = "ci_high")
    public Double ciHigh;

    @Property(name = "regressions")
    public Integer regressions;
}
