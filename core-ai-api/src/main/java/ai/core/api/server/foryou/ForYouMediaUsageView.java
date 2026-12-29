package ai.core.api.server.foryou;

import core.framework.api.json.Property;

import java.util.List;

/**
 * Image and video generation usage over the requested range.
 *
 * @author xander
 */
public class ForYouMediaUsageView {
    @Property(name = "available")
    public Boolean available;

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

    @Property(name = "daily")
    public List<ForYouMediaBucketView> daily;

    @Property(name = "hourly")
    public List<ForYouMediaBucketView> hourly;

    @Property(name = "models")
    public List<ForYouMediaModelUsageView> models;
}
