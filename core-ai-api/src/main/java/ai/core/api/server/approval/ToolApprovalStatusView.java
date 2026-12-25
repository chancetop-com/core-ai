package ai.core.api.server.approval;

import core.framework.api.json.Property;

/**
 * @author Stephen
 */
public enum ToolApprovalStatusView {
    @Property(name = "PENDING")
    PENDING,
    @Property(name = "APPROVED")
    APPROVED,
    @Property(name = "REJECTED")
    REJECTED,
    @Property(name = "EXPIRED")
    EXPIRED,
    @Property(name = "CANCELLED")
    CANCELLED
}
