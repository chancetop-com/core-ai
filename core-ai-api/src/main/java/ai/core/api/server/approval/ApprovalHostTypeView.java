package ai.core.api.server.approval;

import core.framework.api.json.Property;

/**
 * @author Stephen
 */
public enum ApprovalHostTypeView {
    @Property(name = "AGENT_RUN")
    AGENT_RUN,
    @Property(name = "SESSION")
    SESSION
}
