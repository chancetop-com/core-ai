package ai.core.api.server.foryou;

import core.framework.api.json.Property;

/**
 * Image or video generation usage of one model over the requested range.
 *
 * @author xander
 */
public class ForYouMediaModelUsageView {
    @Property(name = "model")
    public String model;

    @Property(name = "media_type")
    public String mediaType;

    @Property(name = "job_count")
    public Long jobCount;

    @Property(name = "image_count")
    public Long imageCount;

    @Property(name = "video_seconds")
    public Double videoSeconds;

    @Property(name = "unknown_duration_jobs")
    public Long unknownDurationJobs;

    @Property(name = "cost_usd")
    public Double costUsd;

    @Property(name = "unpriced_jobs")
    public Long unpricedJobs;
}
