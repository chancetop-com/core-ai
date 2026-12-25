package ai.core.api.server.tool;

import core.framework.api.json.Property;

/**
 * @author Stephen
 */
public enum ToolApprovalModeView {
    @Property(name = "AUTO")
    AUTO,
    @Property(name = "REQUIRE_APPROVAL")
    REQUIRE_APPROVAL
}
