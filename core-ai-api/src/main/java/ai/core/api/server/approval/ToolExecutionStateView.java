package ai.core.api.server.approval;

import core.framework.api.json.Property;

/**
 * @author Stephen
 */
public enum ToolExecutionStateView {
    @Property(name = "NOT_STARTED")
    NOT_STARTED,
    @Property(name = "EXECUTING")
    EXECUTING,
    @Property(name = "EXECUTED")
    EXECUTED,
    @Property(name = "SKIPPED")
    SKIPPED,
    @Property(name = "EXECUTION_UNKNOWN")
    EXECUTION_UNKNOWN
}
