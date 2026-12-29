package ai.core.api.server.foryou;

import core.framework.api.json.Property;

/**
 * Image and video generation usage of one UTC day or hour bucket.
 *
 * @author xander
 */
public class ForYouMediaBucketView {
    @Property(name = "bucket")
    public String bucket;

    @Property(name = "image_jobs")
    public Long imageJobs;

    @Property(name = "image_count")
    public Long imageCount;

    @Property(name = "image_cost_usd")
    public Double imageCostUsd;

    @Property(name = "image_unpriced_jobs")
    public Long imageUnpricedJobs;

    @Property(name = "video_jobs")
    public Long videoJobs;

    @Property(name = "video_seconds")
    public Double videoSeconds;

    @Property(name = "video_unknown_duration_jobs")
    public Long videoUnknownDurationJobs;

    @Property(name = "video_cost_usd")
    public Double videoCostUsd;

    @Property(name = "video_unpriced_jobs")
    public Long videoUnpricedJobs;

    @Property(name = "total_cost_usd")
    public Double totalCostUsd;
}
