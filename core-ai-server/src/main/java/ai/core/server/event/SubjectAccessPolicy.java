package ai.core.server.event;

/**
 * Authorization policy checking whether a user may read events for a subject instance.
 *
 * @author stephen
 */
public interface SubjectAccessPolicy {
    void requireReadable(String ownerUserId, String subjectId);
}
