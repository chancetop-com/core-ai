package ai.core.api.server.agent;

import core.framework.api.json.Property;

/**
 * @author Lim Chen
 */
public enum OnGraderErrorView {
    @Property(name = "FAIL_CLOSED")
    FAIL_CLOSED,
    @Property(name = "FAIL_OPEN")
    FAIL_OPEN
}
