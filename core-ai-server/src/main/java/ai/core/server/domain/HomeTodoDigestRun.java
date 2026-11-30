package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * One daily todo-digest attempt per user and local date. The id is user:date, so the insert decides
 * which replica owns the run and a completed run is never repeated.
 *
 * @author core-ai
 */
public class HomeTodoDigestRun {
    public String id;

    @NotNull
    public String userId;

    /** yyyy-MM-dd in Asia/Shanghai: the day being summarized. */
    @NotNull
    public String runDate;

    /** RUNNING | COMPLETED | FAILED | SKIPPED */
    @NotNull
    public String status;

    public String model;

    public String promptVersion;

    public Integer sessionCount;

    public Integer messageCount;

    public Integer todoCount;

    public Integer skippedCount;

    public String error;

    @NotNull
    public ZonedDateTime startedAt;

    public ZonedDateTime completedAt;
}
