package ai.core.server.quality.domain;

/**
 * Per-rule execution summary. The issue list is the actionable part; this exists so an admin can see which
 * rules ran, how long they took and which model route answered.
 *
 * @author core-ai
 */
public class StoredRuleResult {
    public String ruleId;

    public Integer ruleRevision;

    public QualityIssueStatus status;

    public QualityEnforcement enforcement;

    public Long durationMs;

    public String routeFingerprint;

    public String errorReason;
}
