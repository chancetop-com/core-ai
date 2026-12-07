package ai.core.server.sandbox;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public record SandboxBindingEntry(String sessionId, String sandboxId, ZonedDateTime updatedAt) {
}
