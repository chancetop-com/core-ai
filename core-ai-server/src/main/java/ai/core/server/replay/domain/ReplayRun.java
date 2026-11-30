package ai.core.server.replay.domain;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * One replay execution (a variant of the original request). The full request
 * snapshot is stored so the run is reproducible; samples hold each execution's
 * output and usage.
 *
 * @author stephen
 */
public class ReplayRun {
    public String id;

    public String experimentId;

    public String userId;

    public String label;

    // Full ChatML request snapshot for this variant (reproducible).
    public String request;

    // Execution params; non-null values override the request JSON fields.
    public String model;

    public Double temperature;

    public String reasoningEffort;

    public Integer sampleCount;

    public List<ReplaySample> samples;

    public ReplayRunStatus status;

    public ZonedDateTime createdAt;

    public ZonedDateTime completedAt;
}
