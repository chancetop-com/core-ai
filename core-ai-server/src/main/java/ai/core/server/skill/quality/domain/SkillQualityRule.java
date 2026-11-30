package ai.core.server.skill.quality.domain;

import ai.core.server.quality.domain.QualityRuleLifecycle;

import java.time.ZonedDateTime;

/**
 * Stable logical identity of one skill publish-quality rule. Revisions are immutable; this document only
 * tracks which revision is current and whether the rule is still in use.
 *
 * @author core-ai
 */
public class SkillQualityRule {
    public String id;

    public String key;

    public String name;

    public String category;

    public Boolean builtIn;

    public Integer latestRevision;

    public QualityRuleLifecycle lifecycle;

    public Integer lastTestedRevision;

    public ZonedDateTime lastTestedAt;

    public String lastTestSummary;

    public String createdBy;

    public ZonedDateTime createdAt;

    public String updatedBy;

    public ZonedDateTime updatedAt;

    public ZonedDateTime retiredAt;
}
