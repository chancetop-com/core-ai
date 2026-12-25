package ai.core.server.approval;

import java.time.ZonedDateTime;

/**
 * Domain model for {@code app.tool_approvals}.
 *
 * @author Stephen
 */
public class ToolApprovalRecord {
    public String approvalId;
    public ApprovalHostType hostType;
    public String hostId;
    public String runId;
    public String sessionId;
    public String invocationId;
    public String a2aTaskId;
    public String agentId;
    public String initiatorUserId;
    public String expectedApproverId;
    public String callId;
    public String toolName;
    public String toolSourceType;
    public String toolNamespace;
    public String toolDisplaySource;
    public String matchedRefId;
    public String canonicalArgsJson;
    public String argsSha256;
    public ToolApprovalStatus status;
    public ToolExecutionState executionState;
    public String decidedBy;
    public ApprovalChannel decidedChannel;
    public String decidedKeyId;
    public String decidedTokenId;
    public String decidedIp;
    public String decisionReason;
    public String decisionExternalRef;
    public String businessGuideUrl;
    public ZonedDateTime decidedAt;
    public ZonedDateTime executionStartedAt;
    public ZonedDateTime executedAt;
    public String executionError;
    public ZonedDateTime waitExpiresAt;
    public ApprovalWaitTimeoutAction onWaitTimeout;
    public ZonedDateTime createdAt;
    public ZonedDateTime updatedAt;
}
