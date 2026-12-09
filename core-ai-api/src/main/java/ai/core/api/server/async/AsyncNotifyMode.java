package ai.core.api.server.async;

import core.framework.api.json.Property;

/**
 * Result delivery preference for an asynchronous invocation.
 *
 * @author xander
 */
public enum AsyncNotifyMode {
    @Property(name = "AUTO")
    AUTO,
    @Property(name = "POLL_ONLY")
    POLL_ONLY,
    @Property(name = "KAFKA")
    KAFKA
}
