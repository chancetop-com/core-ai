package ai.core.server.sandbox.snapshot;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * One captured sandbox filesystem snapshot. Two-phase visibility: only status
 * AVAILABLE may be restored; DELETED means the blob still needs cleanup retry.
 *
 * @author xander
 */
public class SandboxSnapshotDoc {
    public static final String STATUS_UPLOADING = "UPLOADING";
    public static final String STATUS_AVAILABLE = "AVAILABLE";
    public static final String STATUS_DELETED = "DELETED";

    public String id;

    @NotNull
    public String sessionId;

    @NotNull
    public String userId;

    @NotNull
    public Long epoch;

    @NotNull
    public String status;

    @NotNull
    public String blobKey;

    public String sha256;

    public Long sizeBytes;

    public Integer fileCount;

    public String image;

    public String runtimeVersion;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime expiresAt;
}
