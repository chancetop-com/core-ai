package ai.core.session.checkpoint;

import java.time.Instant;

/**
 * Pre-mutation snapshot metadata for a single file within a session turn.
 *
 * @author Stephen
 */
public record FileCheckpointRecord(
        String turnId,
        String path,
        boolean existedBefore,
        String blobId,
        String toolName,
        Instant timestamp) {
}
