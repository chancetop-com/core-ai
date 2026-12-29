package ai.core.server.gateway;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * Aggregated image and video generation metrics for one UTC day or hour bucket.
 *
 * @author xander
 */
public class PgMediaUsageBucketRow {
    @Column(name = "bucket")
    public ZonedDateTime bucket;

    @Column(name = "image_jobs")
    public Long imageJobs;

    @Column(name = "image_count")
    public Long imageCount;

    @Column(name = "image_cost_usd")
    public Double imageCostUsd;

    @Column(name = "image_unpriced_jobs")
    public Long imageUnpricedJobs;

    @Column(name = "video_jobs")
    public Long videoJobs;

    @Column(name = "video_seconds")
    public Double videoSeconds;

    @Column(name = "video_unknown_duration_jobs")
    public Long videoUnknownDurationJobs;

    @Column(name = "video_cost_usd")
    public Double videoCostUsd;

    @Column(name = "video_unpriced_jobs")
    public Long videoUnpricedJobs;
}
