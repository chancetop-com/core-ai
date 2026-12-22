package ai.core.server.domain;

import java.util.List;
import java.util.Map;

/**
 * @author Lim Chen
 */
public class OutcomeEvaluationRecord {
    public OutcomeGuardStatus status;

    public Boolean schemaValid;

    public Boolean nativeResponseFormatDegraded;

    public Boolean evidenceTruncated;

    public Integer iterationsUsed;

    public OutcomeGraderMode graderMode;

    public Map<String, Double> probeScores;

    public List<String> failedCriteria;

    public Boolean graderDegraded;

    public String errorMessage;
}
