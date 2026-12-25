package ai.core.api.server.approval;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * @author Stephen
 */
public class PendingApprovalView {
    @NotNull
    @Property(name = "approval_id")
    public String approvalId;

    @NotNull
    @Property(name = "host_type")
    public ApprovalHostTypeView hostType;

    @NotNull
    @Property(name = "host_id")
    public String hostId;

    @NotNull
    @Property(name = "call_id")
    public String callId;

    @NotNull
    @Property(name = "tool_name")
    public String toolName;

    @NotNull
    @Property(name = "tool_source_type")
    public String toolSourceType;

    @Property(name = "tool_display_source")
    public String toolDisplaySource;

    @NotNull
    @Property(name = "canonical_args_json")
    public String canonicalArgsJson;

    @NotNull
    @Property(name = "args_sha256")
    public String argsSha256;

    @NotNull
    @Property(name = "approval_page_url")
    public String approvalPageUrl;

    @Property(name = "auth_url")
    public String authUrl;

    @Property(name = "business_guide_url")
    public String businessGuideUrl;

    @Property(name = "wait_expires_at")
    public ZonedDateTime waitExpiresAt;

    @NotNull
    @Property(name = "created_at")
    public ZonedDateTime createdAt;
}
