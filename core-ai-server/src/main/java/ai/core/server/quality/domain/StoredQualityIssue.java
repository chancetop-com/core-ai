package ai.core.server.quality.domain;

/**
 * Persisted issue. It keeps the enforcement under which the result was produced because the same rule can
 * be evaluated as SHADOW for one run and BLOCK for the next; the report must not reinterpret old results.
 *
 * @author core-ai
 */
public class StoredQualityIssue {
    public String ruleId;

    public Integer ruleRevision;

    public String ruleName;

    public String ruleRequirement;

    public QualityIssueStatus status;

    public QualityEnforcement enforcement;

    public String fieldPath;

    public QualityEvidenceKind evidenceKind;

    public String evidenceText;

    public String locationPrecision;

    public String message;

    public String suggestion;

    public String decisionType;

    public String questionId;

    public String predicate;

    public String polarity;

    public String decisionMetric;

    public Double affirmativeProbability;

    public Double affirmativeThreshold;

    public Double negativeThreshold;

    public String decisionMapping;

    public String issueReason;

    public Boolean retryable;

    public QualityRecommendedAction recommendedAction;

    public Integer actualCount;

    public Integer maxCount;

    public String category;

    public String resourceType;

    public String resourceId;

    public String subagentId;
}
