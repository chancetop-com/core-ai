package ai.core.server.skill.quality.domain;

import java.time.ZonedDateTime;

/**
 * Single-document activation pointer for the skill policy. Switching policies is one conditional write.
 *
 * @author core-ai
 */
public class SkillQualityPolicyHead {
    public String id;

    public String scope;

    public Integer activeRevision;

    public Integer generation;

    public String updatedBy;

    public ZonedDateTime updatedAt;
}
