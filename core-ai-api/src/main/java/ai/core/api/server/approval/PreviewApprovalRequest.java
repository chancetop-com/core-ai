package ai.core.api.server.approval;

import core.framework.api.json.Property;

/**
 * @author Stephen
 */
public class PreviewApprovalRequest {
    @Property(name = "token")
    public String token;
}
