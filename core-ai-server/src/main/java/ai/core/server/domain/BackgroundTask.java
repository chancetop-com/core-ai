package ai.core.server.domain;

import ai.core.server.task.TaskStatus;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Persistent record of a background maintenance task execution.
 * {@code _id} = {@code {type}:{date}} (e.g. "TRACE_DAILY_MAINTENANCE:2026-06-25"),
 * guaranteeing at most one run per type per day and providing natural sort order.
 *
 * @author cyril
 */
public class BackgroundTask {
    public String id;

    public String type;

    public TaskStatus status;

    public String statusText;

    public String claimedBy;

    public ZonedDateTime startedAt;

    public ZonedDateTime completedAt;

    public Integer retryCount;

    public List<String> logs;

    public String taskState;
}
