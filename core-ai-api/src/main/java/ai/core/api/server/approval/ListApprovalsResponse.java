package ai.core.api.server.approval;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.util.List;

/**
 * @author Stephen
 */
public class ListApprovalsResponse {
    @NotNull
    @Property(name = "approvals")
    public List<ToolApprovalView> approvals;
}
