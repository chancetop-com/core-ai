package ai.core.session.context;

import ai.core.llm.domain.RoleType;

/**
 * @author xander
 */
public record SessionContextMessage(String id, String turnId, long seq, RoleType role,
                                    String payloadJson, String blobRef, boolean inherited) {
}
