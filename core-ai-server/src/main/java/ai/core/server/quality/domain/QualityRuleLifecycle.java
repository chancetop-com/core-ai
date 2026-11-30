package ai.core.server.quality.domain;

/**
 * @author core-ai
 */
public enum QualityRuleLifecycle {
    DRAFT,
    TESTED,
    SHADOW,
    ENFORCING,
    RETIRED
}
