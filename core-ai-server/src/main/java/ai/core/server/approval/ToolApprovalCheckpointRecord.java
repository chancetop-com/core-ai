package ai.core.server.approval;

import java.time.ZonedDateTime;

/**
 * Domain model for {@code app.tool_approval_checkpoints}.
 *
 * @author Stephen
 */
public class ToolApprovalCheckpointRecord {
    public ApprovalHostType hostType;
    public String hostId;
    public String runId;
    public String sessionId;
    public String invocationId;
    public String a2aTaskId;
    public String sessionTurnId;
    public String sessionCommandMode;
    public String approvalId;
    public Integer checkpointVersion;
    public String originalInput;
    public String agentPersistenceJson;
    public String harnessStateJson;
    public String definitionSnapshotJson;
    public String pendingCallJson;
    public String remainingCallsJson;
    public String runtimeVariablesJson;
    public String attachmentsJson;
    public String channelTargetJson;
    public Integer turnsUsed;
    public Long activeElapsedMs;
    public ZonedDateTime pausedAt;
    public Long tokenInput;
    public Long tokenOutput;
    public Long tokenCached;
    public Double costUsd;
    public String parentTraceId;
    public String parentSpanId;
    public CheckpointResumeState resumeState;
    public String resumeOwnerPod;
    public ZonedDateTime resumeLeaseUntil;
    public Long resumeEpoch;
    public Integer resumeAttempts;
    public String lastError;
    public ZonedDateTime createdAt;
    public ZonedDateTime updatedAt;
}
