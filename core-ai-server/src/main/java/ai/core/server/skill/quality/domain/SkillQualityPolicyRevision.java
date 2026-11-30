package ai.core.server.skill.quality.domain;

import ai.core.server.quality.domain.QualityRuleBinding;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Immutable snapshot of which skill rule revisions were enforced, and how, for every skill write.
 *
 * @author core-ai
 */
public class SkillQualityPolicyRevision {
    public String id;

    public Integer revision;

    public String scope;

    public List<QualityRuleBinding> bindings;

    /** Skill names or namespace/name pairs that skip the gate entirely; audited with the policy revision. */
    public List<String> exemptions;

    public String changeReason;

    public String activatedBy;

    public ZonedDateTime activatedAt;

    public Integer generation;
}
