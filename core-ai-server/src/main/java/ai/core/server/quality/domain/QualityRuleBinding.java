package ai.core.server.quality.domain;

/**
 * One (rule revision, enforcement) pair inside a policy. Plain nested value, not a collection.
 *
 * @author core-ai
 */
public class QualityRuleBinding {
    public String ruleId;

    public Integer ruleRevision;

    public QualityEnforcement enforcement;
}
