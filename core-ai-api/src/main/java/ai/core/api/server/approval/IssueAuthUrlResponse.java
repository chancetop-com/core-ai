package ai.core.api.server.approval;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * @author Stephen
 */
public class IssueAuthUrlResponse {
    @NotNull
    @Property(name = "auth_url")
    public String authUrl;

    @NotNull
    @Property(name = "approval_page_url")
    public String approvalPageUrl;

    @NotNull
    @Property(name = "token_id")
    public String tokenId;

    @NotNull
    @Property(name = "token_expires_at")
    public ZonedDateTime tokenExpiresAt;

    @Property(name = "wait_expires_at")
    public ZonedDateTime waitExpiresAt;
}
