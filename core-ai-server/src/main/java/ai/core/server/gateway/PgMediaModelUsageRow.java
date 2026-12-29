package ai.core.server.gateway;

import core.framework.db.Column;

/**
 * Aggregated image or video generation metrics for one model.
 *
 * @author xander
 */
public class PgMediaModelUsageRow {
    @Column(name = "media_type")
    public String mediaType;

    @Column(name = "model")
    public String model;

    @Column(name = "job_count")
    public Long jobCount;

    @Column(name = "image_count")
    public Long imageCount;

    @Column(name = "video_seconds")
    public Double videoSeconds;

    @Column(name = "unknown_duration_jobs")
    public Long unknownDurationJobs;

    @Column(name = "cost_usd")
    public Double costUsd;

    @Column(name = "unpriced_jobs")
    public Long unpricedJobs;
}
