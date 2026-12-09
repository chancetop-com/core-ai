package ai.core.api.server.async;

import core.framework.api.json.Property;

/**
 * Delivery state of the terminal Kafka notification for an invocation.
 *
 * @author xander
 */
public enum AsyncNotificationStatus {
    @Property(name = "NOT_REQUESTED")
    NOT_REQUESTED,
    @Property(name = "PENDING")
    PENDING,
    @Property(name = "SENT")
    SENT,
    @Property(name = "BLOCKED")
    BLOCKED
}
