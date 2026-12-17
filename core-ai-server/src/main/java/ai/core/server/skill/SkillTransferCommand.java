package ai.core.server.skill;

import java.time.ZonedDateTime;

/**
 * Write intent for one in-place namespace transfer, executed atomically by the namespace store.
 *
 * @author core-ai
 */
public record SkillTransferCommand(String skillId, String targetNamespace, String actorUserId,
                                   Integer expectedRevision, boolean createAlias, String reason,
                                   ZonedDateTime now) {
}
