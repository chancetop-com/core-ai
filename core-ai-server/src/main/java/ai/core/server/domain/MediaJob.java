package ai.core.server.domain;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * @author Stephen
 */
public class MediaJob {
    public String id;

    public String userId;

    public String sessionId;

    public String agentRunId;

    public String providerId;

    public String upstreamVideoId;

    // provider-native continuation handle (tier 1): images have no upstream_video_id equivalent
    public String upstreamInteractionId;

    // upstream-side asset still reachable by the producing provider (tier 2), e.g. a KIE result URL
    // or an asset://{assetId} handle — reusing it moves zero bytes and outlives a signed URL
    public String upstreamAssetUrl;

    public ZonedDateTime upstreamAssetExpiresAt;

    public String parentJobId;

    public String requestedModel;

    public String resolvedModel;

    // generation prompt; carried into the media trace as its input payload
    public String prompt;

    // the input side of the generation, so the row explains itself: reference assets, mask, edited-from video
    public List<MediaJobInput> inputs;

    public String requestedSize;

    public String requestedQuality;

    public Integer requestedCount;

    public String outputFormat;

    public Integer outputCompression;

    public String background;

    public String state;

    public Integer progress;

    public String error;

    public String fileId;

    public String fileName;

    public String contentType;

    // video artifact lifecycle: pending -> storing -> stored / expired / failed
    public String artifactState;

    public String artifactError;

    public Long artifactSize;

    public ZonedDateTime artifactStoredAt;

    public Integer artifactAttempts;

    public ZonedDateTime artifactNextAttemptAt;

    public ZonedDateTime artifactClaimedAt;

    public String posterFileId;

    public ZonedDateTime posterAttemptedAt;

    public Double durationSeconds;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;

    public ZonedDateTime completedAt;

    public String mediaType;

    public Integer requestedSeconds;

    public Double mediaUnits;

    public String mediaUnitType;

    public Double creditsConsumed;

    public Double costUsd;

    public String costSource;

    public String pricingModelId;
}
