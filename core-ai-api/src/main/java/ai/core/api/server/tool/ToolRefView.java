package ai.core.api.server.tool;

import core.framework.api.json.Property;

import java.util.List;

/**
 * API view for a structured tool reference, replacing plain toolId strings.
 * Contains the tool identifier, its source type, and an optional source name.
 *
 * @author stephen
 */
public class ToolRefView {
    @Property(name = "id")
    public String id;

    @Property(name = "type")
    public String type;

    @Property(name = "source")
    public String source;

    @Property(name = "approval_mode")
    public ToolApprovalModeView approvalMode;

    @Property(name = "approval_wait_timeout_seconds")
    public Integer approvalWaitTimeoutSeconds;

    @Property(name = "approval_token_ttl_seconds")
    public Integer approvalTokenTtlSeconds;

    @Property(name = "on_wait_timeout")
    public ApprovalWaitTimeoutActionView onWaitTimeout;

    @Property(name = "require_approval_tool_names")
    public List<String> requireApprovalToolNames;

    @Property(name = "approval_guide_url")
    public String approvalGuideUrl;
}
