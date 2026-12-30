package ai.core.server.domain;

import java.util.List;

/**
 * @author stephen
 */
public interface SessionAttachmentRefRepository {
    void insert(SessionAttachmentRef reference);

    boolean insertIfAbsent(SessionAttachmentRef reference);

    SessionAttachmentRef findOwned(String referenceId, String sessionId, String userId);

    /** Owned references whose id starts with {@code prefix}. */
    List<SessionAttachmentRef> findOwnedByPrefix(String prefix, String sessionId, String userId);

    List<SessionAttachmentRef> findOwnedVideos(String sessionId, String userId);

    void attachFile(String referenceId, String fileId);

    default SessionAttachmentRef findBySource(String sessionId, String userId, String container, String blobName) {
        return findAllBySource(sessionId, userId, container, blobName).stream().findFirst().orElse(null);
    }

    /** Every record of one file: a picture sent in chat has one as an image and another as a sandbox file. */
    List<SessionAttachmentRef> findAllBySource(String sessionId, String userId, String container, String blobName);

    List<SessionAttachmentRef> findSandboxAttachments(String sessionId, String userId);

    /** Media-store objects owned by the session, oldest first (budget and cleanup bookkeeping). */
    List<SessionAttachmentRef> findOwnedMedia(String sessionId, String userId);

    /** Media objects written before {@code cutoff}, across sessions; the TTL sweep. */
    List<SessionAttachmentRef> findExpiredMedia(java.time.ZonedDateTime cutoff, int limit);

    void delete(String referenceId);
}
