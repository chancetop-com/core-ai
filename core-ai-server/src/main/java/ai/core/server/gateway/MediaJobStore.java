package ai.core.server.gateway;

import ai.core.server.domain.MediaJob;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * @author stephen
 */
public interface MediaJobStore {
    Optional<MediaJob> get(String id);

    void insert(MediaJob job);

    void replace(MediaJob job);

    Optional<MediaJob> findLatestCompleted(String sessionId, String userId, String mediaType);

    MediaJobPage list(String mediaType, String costSource, String userId, int offset, int limit);

    boolean claimArtifact(String jobId);

    void releaseStaleClaims();

    List<MediaJob> posterCandidates(int limit);

    List<MediaJob> backfillCandidates(int limit);

    List<MediaJob> staleVideoJobs(int limit);

    default List<MediaUsageBucket> usageTrend(String userId, ZonedDateTime from, ZonedDateTime to, boolean hourly) {
        return List.of();
    }

    default List<MediaModelUsage> modelUsage(String userId, ZonedDateTime from, ZonedDateTime to) {
        return List.of();
    }

    record MediaJobPage(long total, List<MediaJob> jobs) {
    }

    record MediaUsageBucket(ZonedDateTime bucket, long imageJobs, long imageCount, double imageCostUsd,
                            long imageUnpricedJobs, long videoJobs, double videoSeconds, long videoUnknownDurationJobs,
                            double videoCostUsd, long videoUnpricedJobs) {
    }

    record MediaModelUsage(String mediaType, String model, long jobCount, long imageCount, double videoSeconds,
                           long unknownDurationJobs, double costUsd, long unpricedJobs) {
    }
}
