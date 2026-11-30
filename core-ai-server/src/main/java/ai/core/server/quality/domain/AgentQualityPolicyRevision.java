package ai.core.server.quality.domain;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Immutable snapshot of "which rule revisions were enforced, and how" for one publish.
 *
 * @author core-ai
 */
public class AgentQualityPolicyRevision {
    public String id;

    public Integer revision;

    public String scope;

    public List<QualityRuleBinding> bindings;

    /** Agent ids that skip the gate entirely; admin-managed and audited with the policy revision. */
    public List<String> exemptions;

    public String changeReason;

    public String activatedBy;

    public ZonedDateTime activatedAt;

    public Integer generation;
}
