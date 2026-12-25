package ai.core.api.server.async;

import core.framework.api.json.Property;

/**
 * Lifecycle state of an asynchronous agent or LLM invocation.
 *
 * @author xander
 */
public enum AsyncInvocationStatus {
    @Property(name = "QUEUED")
    QUEUED,
    @Property(name = "LEASED")
    LEASED,
    @Property(name = "RUNNING")
    RUNNING,
    @Property(name = "WAITING_APPROVAL")
    WAITING_APPROVAL,
    @Property(name = "CANCEL_REQUESTED")
    CANCEL_REQUESTED,
    @Property(name = "SUCCEEDED")
    SUCCEEDED,
    @Property(name = "FAILED")
    FAILED,
    @Property(name = "TIMED_OUT")
    TIMED_OUT,
    @Property(name = "CANCELLED")
    CANCELLED,
    @Property(name = "UNKNOWN")
    UNKNOWN,
    @Property(name = "REJECTED")
    REJECTED
}
