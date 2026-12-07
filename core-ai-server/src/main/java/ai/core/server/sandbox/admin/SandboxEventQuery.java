package ai.core.server.sandbox.admin;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public record SandboxEventQuery(
        String q,
        String sandboxId,
        String sessionId,
        String userId,
        String severity,
        String failureCode,
        String eventType,
        boolean onlyFailures,
        ZonedDateTime since,
        int limit,
        int offset
) {
}
