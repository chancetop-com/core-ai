package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * Session-bound scheduled task. When the cron expression fires, the task's input is
 * injected into the originating session so the agent continues executing there —
 * unlike {@link AgentSchedule}, which starts a new agent run.
 *
 * @author stephen
 */
public class SessionSchedule {
    public String id;

    @NotNull
    public String sessionId;

    @NotNull
    public String userId;

    public String name;

    @NotNull
    public String cronExpression;

    @NotNull
    public String timezone;

    public String input;

    @NotNull
    public Boolean enabled;

    @NotNull
    public ZonedDateTime nextRunAt;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime updatedAt;
}
