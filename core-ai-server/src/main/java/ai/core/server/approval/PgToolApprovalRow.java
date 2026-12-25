package ai.core.server.approval;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * PostgreSQL row view for {@code app.tool_approvals}.
 *
 * @author Stephen
 */
public class PgToolApprovalRow {
    @Column(name = "approval_id")
    public String approvalId;

    @Column(name = "host_type")
    public String hostType;

    @Column(name = "host_id")
    public String hostId;

    @Column(name = "run_id")
    public String runId;

    @Column(name = "session_id")
    public String sessionId;

    @Column(name = "invocation_id")
    public String invocationId;

    @Column(name = "a2a_task_id")
    public String a2aTaskId;

    @Column(name = "agent_id")
    public String agentId;

    @Column(name = "initiator_user_id")
    public String initiatorUserId;

    @Column(name = "expected_approver_id")
    public String expectedApproverId;

    @Column(name = "call_id")
    public String callId;

    @Column(name = "tool_name")
    public String toolName;

    @Column(name = "tool_source_type")
    public String toolSourceType;

    @Column(name = "tool_namespace")
    public String toolNamespace;

    @Column(name = "tool_display_source")
    public String toolDisplaySource;

    @Column(name = "matched_ref_id")
    public String matchedRefId;

    @Column(name = "canonical_args_json")
    public String canonicalArgsJson;

    @Column(name = "args_sha256")
    public String argsSha256;

    @Column(name = "status")
    public String status;

    @Column(name = "execution_state")
    public String executionState;

    @Column(name = "decided_by")
    public String decidedBy;

    @Column(name = "decided_channel")
    public String decidedChannel;

    @Column(name = "decided_key_id")
    public String decidedKeyId;

    @Column(name = "decided_token_id")
    public String decidedTokenId;

    @Column(name = "decided_ip")
    public String decidedIp;

    @Column(name = "decision_reason")
    public String decisionReason;

    @Column(name = "decision_external_ref")
    public String decisionExternalRef;

    @Column(name = "business_guide_url")
    public String businessGuideUrl;

    @Column(name = "decided_at")
    public ZonedDateTime decidedAt;

    @Column(name = "execution_started_at")
    public ZonedDateTime executionStartedAt;

    @Column(name = "executed_at")
    public ZonedDateTime executedAt;

    @Column(name = "execution_error")
    public String executionError;

    @Column(name = "wait_expires_at")
    public ZonedDateTime waitExpiresAt;

    @Column(name = "on_wait_timeout")
    public String onWaitTimeout;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;

    @Column(name = "updated_at")
    public ZonedDateTime updatedAt;
}
