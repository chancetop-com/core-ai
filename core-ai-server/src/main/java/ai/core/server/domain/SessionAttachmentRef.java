package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class SessionAttachmentRef {
    public static final String KIND_SANDBOX = "SANDBOX";
    public static final String KIND_VIDEO = "VIDEO";
    /** A picture the user sent. The file belongs to the upload, so nothing that reads it may delete it. */
    public static final String KIND_IMAGE = "IMAGE";
    /** A session media object owned by the media store; it may have no originating message. */
    public static final String KIND_MEDIA = "MEDIA";

    public String id;

    public String sessionId;

    public String userId;

    public String container;

    public String blobName;

    public String sourceETag;

    public String contentType;

    public String fileName;

    public String kind;

    public String targetPath;

    public Long sourceSizeBytes;

    // server file record behind the blob when the reference was minted from one (rendered drama clip), so per-file
    // memories such as recorded video understanding can find their subject; null for direct human uploads
    public String fileId;

    public ZonedDateTime createdAt;
}
