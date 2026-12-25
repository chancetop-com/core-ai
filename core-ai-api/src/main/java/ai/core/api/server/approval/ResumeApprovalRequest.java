package ai.core.api.server.approval;

import core.framework.api.json.Property;

/**
 * @author Stephen
 */
public class ResumeApprovalRequest {
    @Property(name = "reason")
    public String reason;

    @Property(name = "external_ref")
    public String externalRef;

    @Property(name = "expected_args_sha256")
    public String expectedArgsSha256;
}
