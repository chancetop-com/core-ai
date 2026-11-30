package ai.core.server.quality.domain;

import java.time.ZonedDateTime;

/**
 * Single-document activation pointer. Switching the active policy is one conditional write, never a loop
 * of per-rule toggles that could leave a half-applied policy visible.
 *
 * @author core-ai
 */
public class AgentQualityPolicyHead {
    public String id;

    public String scope;

    public Integer activeRevision;

    public Integer generation;

    public String updatedBy;

    public ZonedDateTime updatedAt;
}
