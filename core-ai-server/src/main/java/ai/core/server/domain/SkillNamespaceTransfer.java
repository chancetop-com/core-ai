package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * Immutable audit record of one in-place skill namespace transfer.
 *
 * @author core-ai
 */
public class SkillNamespaceTransfer {
    public String id;

    public String skillId;

    public String fromNamespace;

    public String toNamespace;

    public String fromQualifiedName;

    public String toQualifiedName;

    public String fromUserId;

    public String actorUserId;

    public String reason;

    public Boolean aliasCreated;

    public ZonedDateTime createdAt;
}
