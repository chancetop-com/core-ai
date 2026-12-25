package ai.core.api.server.approval;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * @author Stephen
 */
public class ApprovalDecisionRequest {
    @NotNull
    @Property(name = "decision")
    public ApprovalDecisionActionView decision;

    @Property(name = "reason")
    public String reason;

    @Property(name = "external_ref")
    public String externalRef;

    @Property(name = "token")
    public String token;

    @Property(name = "expected_args_sha256")
    public String expectedArgsSha256;
}
