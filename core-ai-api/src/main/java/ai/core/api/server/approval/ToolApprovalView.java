package ai.core.api.server.approval;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * @author Stephen
 */
public class ToolApprovalView {
    @NotNull
    @Property(name = "approval_id")
    public String approvalId;

    @NotNull
    @Property(name = "host_type")
    public ApprovalHostTypeView hostType;

    @NotNull
    @Property(name = "host_id")
    public String hostId;

    @Property(name = "run_id")
    public String runId;

    @Property(name = "session_id")
    public String sessionId;

    @Property(name = "a2a_task_id")
    public String a2aTaskId;

    @Property(name = "agent_id")
    public String agentId;

    @NotNull
    @Property(name = "initiator_user_id")
    public String initiatorUserId;

    @NotNull
    @Property(name = "expected_approver_id")
    public String expectedApproverId;

    @NotNull
    @Property(name = "call_id")
    public String callId;

    @NotNull
    @Property(name = "tool_name")
    public String toolName;

    @NotNull
    @Property(name = "tool_source_type")
    public String toolSourceType;

    @Property(name = "tool_namespace")
    public String toolNamespace;

    @Property(name = "tool_display_source")
    public String toolDisplaySource;

    @NotNull
    @Property(name = "canonical_args_json")
    public String canonicalArgsJson;

    @NotNull
    @Property(name = "args_sha256")
    public String argsSha256;

    @NotNull
    @Property(name = "status")
    public ToolApprovalStatusView status;

    @NotNull
    @Property(name = "execution_state")
    public ToolExecutionStateView executionState;

    @Property(name = "decided_by")
    public String decidedBy;

    @Property(name = "decided_channel")
    public String decidedChannel;

    @Property(name = "decided_key_id")
    public String decidedKeyId;

    @Property(name = "decision_reason")
    public String decisionReason;

    @Property(name = "decision_external_ref")
    public String decisionExternalRef;

    @Property(name = "business_guide_url")
    public String businessGuideUrl;

    @NotNull
    @Property(name = "approval_page_url")
    public String approvalPageUrl;

    @Property(name = "wait_expires_at")
    public ZonedDateTime waitExpiresAt;

    @Property(name = "waiting_seconds")
    public Long waitingSeconds;

    @Property(name = "can_decide")
    public Boolean canDecide;

    @Property(name = "sandbox_ephemeral_notice")
    public String sandboxEphemeralNotice;

    @Property(name = "decided_at")
    public ZonedDateTime decidedAt;

    @NotNull
    @Property(name = "created_at")
    public ZonedDateTime createdAt;

    @NotNull
    @Property(name = "updated_at")
    public ZonedDateTime updatedAt;
}
