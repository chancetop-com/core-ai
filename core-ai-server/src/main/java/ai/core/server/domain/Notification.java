package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class Notification {
    public String id;

    @NotNull
    public String userId;

    @NotNull
    public NotificationCategory category;

    @NotNull
    public NotificationType type;

    @NotNull
    public String title;

    @NotNull
    public String message;

    public String agentId;

    public String sessionId;

    /** Optional idempotency key for system-generated notifications; null for user/agent notifications. */
    public String dedupeKey;

    @NotNull
    public NotificationStatus status;

    @NotNull
    public ZonedDateTime createdAt;

    public ZonedDateTime readAt;
}
