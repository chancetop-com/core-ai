package ai.core.server.approval;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * PostgreSQL row view for {@code app.tool_approval_checkpoints}.
 *
 * @author Stephen
 */
public class PgToolApprovalCheckpointRow {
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

    @Column(name = "session_turn_id")
    public String sessionTurnId;

    @Column(name = "session_command_mode")
    public String sessionCommandMode;

    @Column(name = "approval_id")
    public String approvalId;

    @Column(name = "checkpoint_version")
    public Integer checkpointVersion;

    @Column(name = "original_input")
    public String originalInput;

    @Column(name = "agent_persistence_json")
    public String agentPersistenceJson;

    @Column(name = "harness_state_json")
    public String harnessStateJson;

    @Column(name = "definition_snapshot_json")
    public String definitionSnapshotJson;

    @Column(name = "pending_call_json")
    public String pendingCallJson;

    @Column(name = "remaining_calls_json")
    public String remainingCallsJson;

    @Column(name = "runtime_variables_json")
    public String runtimeVariablesJson;

    @Column(name = "attachments_json")
    public String attachmentsJson;

    @Column(name = "channel_target_json")
    public String channelTargetJson;

    @Column(name = "turns_used")
    public Integer turnsUsed;

    @Column(name = "active_elapsed_ms")
    public Long activeElapsedMs;

    @Column(name = "paused_at")
    public ZonedDateTime pausedAt;

    @Column(name = "token_input")
    public Long tokenInput;

    @Column(name = "token_output")
    public Long tokenOutput;

    @Column(name = "token_cached")
    public Long tokenCached;

    @Column(name = "cost_usd")
    public Double costUsd;

    @Column(name = "parent_trace_id")
    public String parentTraceId;

    @Column(name = "parent_span_id")
    public String parentSpanId;

    @Column(name = "resume_state")
    public String resumeState;

    @Column(name = "resume_owner_pod")
    public String resumeOwnerPod;

    @Column(name = "resume_lease_until")
    public ZonedDateTime resumeLeaseUntil;

    @Column(name = "resume_epoch")
    public Long resumeEpoch;

    @Column(name = "resume_attempts")
    public Integer resumeAttempts;

    @Column(name = "last_error")
    public String lastError;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;

    @Column(name = "updated_at")
    public ZonedDateTime updatedAt;
}
