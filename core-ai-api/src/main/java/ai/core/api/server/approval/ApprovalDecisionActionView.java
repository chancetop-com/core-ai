package ai.core.api.server.approval;

import core.framework.api.json.Property;

/**
 * @author Stephen
 */
public enum ApprovalDecisionActionView {
    @Property(name = "APPROVE")
    APPROVE,
    @Property(name = "REJECT")
    REJECT
}
