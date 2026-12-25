package ai.core.server.approval;

/**
 * Maps PostgreSQL row views to domain approval records.
 *
 * @author Stephen
 */
final class PgToolApprovalRowMapper {
    static ToolApprovalRecord toApproval(PgToolApprovalRow row) {
        var record = new ToolApprovalRecord();
        record.approvalId = row.approvalId;
        record.hostType = ApprovalHostType.valueOf(row.hostType);
        record.hostId = row.hostId;
        record.runId = row.runId;
        record.sessionId = row.sessionId;
        record.invocationId = row.invocationId;
        record.a2aTaskId = row.a2aTaskId;
        record.agentId = row.agentId;
        record.initiatorUserId = row.initiatorUserId;
        record.expectedApproverId = row.expectedApproverId;
        record.callId = row.callId;
        record.toolName = row.toolName;
        record.toolSourceType = row.toolSourceType;
        record.toolNamespace = row.toolNamespace;
        record.toolDisplaySource = row.toolDisplaySource;
        record.matchedRefId = row.matchedRefId;
        record.canonicalArgsJson = row.canonicalArgsJson;
        record.argsSha256 = row.argsSha256;
        record.status = ToolApprovalStatus.valueOf(row.status);
        record.executionState = ToolExecutionState.valueOf(row.executionState);
        record.decidedBy = row.decidedBy;
        record.decidedChannel = row.decidedChannel != null ? ApprovalChannel.valueOf(row.decidedChannel) : null;
        record.decidedKeyId = row.decidedKeyId;
        record.decidedTokenId = row.decidedTokenId;
        record.decidedIp = row.decidedIp;
        record.decisionReason = row.decisionReason;
        record.decisionExternalRef = row.decisionExternalRef;
        record.businessGuideUrl = row.businessGuideUrl;
        record.decidedAt = row.decidedAt;
        record.executionStartedAt = row.executionStartedAt;
        record.executedAt = row.executedAt;
        record.executionError = row.executionError;
        record.waitExpiresAt = row.waitExpiresAt;
        record.onWaitTimeout = ApprovalWaitTimeoutAction.parseOrDefault(row.onWaitTimeout);
        record.createdAt = row.createdAt;
        record.updatedAt = row.updatedAt;
        return record;
    }

    static ToolApprovalTokenRecord toToken(PgToolApprovalTokenRow row) {
        var record = new ToolApprovalTokenRecord();
        record.tokenId = row.tokenId;
        record.approvalId = row.approvalId;
        record.tokenHash = row.tokenHash;
        record.issuedBy = row.issuedBy;
        record.issuedChannel = row.issuedChannel;
        record.expiresAt = row.expiresAt;
        record.consumedAt = row.consumedAt;
        record.revokedAt = row.revokedAt;
        record.createdAt = row.createdAt;
        return record;
    }

    static ToolApprovalCheckpointRecord toCheckpoint(PgToolApprovalCheckpointRow row) {
        var record = new ToolApprovalCheckpointRecord();
        record.hostType = ApprovalHostType.valueOf(row.hostType);
        record.hostId = row.hostId;
        record.runId = row.runId;
        record.sessionId = row.sessionId;
        record.invocationId = row.invocationId;
        record.a2aTaskId = row.a2aTaskId;
        record.sessionTurnId = row.sessionTurnId;
        record.sessionCommandMode = row.sessionCommandMode;
        record.approvalId = row.approvalId;
        record.checkpointVersion = row.checkpointVersion;
        record.originalInput = row.originalInput;
        record.agentPersistenceJson = row.agentPersistenceJson;
        record.harnessStateJson = row.harnessStateJson;
        record.definitionSnapshotJson = row.definitionSnapshotJson;
        record.pendingCallJson = row.pendingCallJson;
        record.remainingCallsJson = row.remainingCallsJson;
        record.runtimeVariablesJson = row.runtimeVariablesJson;
        record.attachmentsJson = row.attachmentsJson;
        record.channelTargetJson = row.channelTargetJson;
        record.turnsUsed = row.turnsUsed;
        record.activeElapsedMs = row.activeElapsedMs;
        record.pausedAt = row.pausedAt;
        record.tokenInput = row.tokenInput;
        record.tokenOutput = row.tokenOutput;
        record.tokenCached = row.tokenCached;
        record.costUsd = row.costUsd;
        record.parentTraceId = row.parentTraceId;
        record.parentSpanId = row.parentSpanId;
        record.resumeState = CheckpointResumeState.valueOf(row.resumeState);
        record.resumeOwnerPod = row.resumeOwnerPod;
        record.resumeLeaseUntil = row.resumeLeaseUntil;
        record.resumeEpoch = row.resumeEpoch;
        record.resumeAttempts = row.resumeAttempts;
        record.lastError = row.lastError;
        record.createdAt = row.createdAt;
        record.updatedAt = row.updatedAt;
        return record;
    }

    private PgToolApprovalRowMapper() {
    }
}
