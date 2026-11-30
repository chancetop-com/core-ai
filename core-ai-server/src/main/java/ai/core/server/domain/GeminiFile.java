package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class GeminiFile {
    public String id;

    public String userId;

    public String providerId;

    public String upstreamModel;

    public String container;

    public String blobName;

    public String contentType;

    public String fileName;

    public Long sourceSizeBytes;

    public String sourceETag;

    public String geminiFileName;

    public String geminiFileUri;

    public GeminiFileState state;

    public String failureReason;

    public ZonedDateTime expiresAt;

    public String uploadLeaseOwner;

    public ZonedDateTime uploadLeaseExpiresAt;

    public ZonedDateTime lastVerifiedAt;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;

    public enum GeminiFileState {
        PROCESSING,
        ACTIVE,
        FAILED,
        EXPIRED
    }
}
