package ai.core.api.server.tool;

import core.framework.api.json.Property;

/**
 * @author Stephen
 */
public enum ApprovalWaitTimeoutActionView {
    @Property(name = "TERMINATE_TIMEOUT")
    TERMINATE_TIMEOUT,
    @Property(name = "REJECT_AND_CONTINUE")
    REJECT_AND_CONTINUE
}
