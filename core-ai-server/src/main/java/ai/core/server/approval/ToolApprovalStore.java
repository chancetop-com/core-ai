package ai.core.server.approval;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Host-agnostic persistence contract for tool approvals, capability tokens, and pause checkpoints.
 *
 * @author Stephen
 */
public interface ToolApprovalStore {
    void insertApproval(ToolApprovalRecord approval);

    Optional<ToolApprovalRecord> findApproval(String approvalId);

    Optional<ToolApprovalRecord> findPendingByHost(ApprovalHostType hostType, String hostId);

    Optional<ToolApprovalRecord> findPendingByHostAndCall(ApprovalHostType hostType, String hostId, String callId);

    List<ToolApprovalRecord> findByHost(ApprovalHostType hostType, String hostId);

    List<ToolApprovalRecord> listApprovals(ApprovalQuery query);

    long countApprovals(ApprovalQuery query);

    boolean decidePending(String approvalId, ToolApprovalStatus newStatus, ToolExecutionState newExecutionState,
                          DecisionAudit audit, ZonedDateTime now);

    boolean expirePending(String approvalId, ZonedDateTime now);

    boolean cancelPendingByHost(ApprovalHostType hostType, String hostId, String reason, ZonedDateTime now);

    boolean markExecutionStarting(String approvalId, ZonedDateTime now);

    boolean markExecutionFinished(String approvalId, ZonedDateTime now);

    boolean markExecutionUnknown(String approvalId, String error, ZonedDateTime now);

    boolean markExecutionSkipped(String approvalId, String error, ZonedDateTime now);

    List<ToolApprovalRecord> findExpiredPendingApprovals(ZonedDateTime now, int limit);

    void insertToken(ToolApprovalTokenRecord token);

    Optional<ToolApprovalTokenRecord> findTokenByHash(String tokenHash);

    long countActiveTokens(String approvalId, ZonedDateTime now);

    boolean consumeToken(String tokenId, ZonedDateTime now);

    int revokeAllActiveTokens(String approvalId, ZonedDateTime now);

    void upsertCheckpoint(ToolApprovalCheckpointRecord checkpoint);

    Optional<ToolApprovalCheckpointRecord> findCheckpoint(ApprovalHostType hostType, String hostId);

    boolean markCheckpointReady(ApprovalHostType hostType, String hostId, String approvalId, ZonedDateTime now);

    boolean markCheckpointTerminal(ApprovalHostType hostType, String hostId, CheckpointResumeState state,
                                   String lastError, ZonedDateTime now);

    List<HostKey> findReadyCheckpoints(int limit);

    Optional<ToolApprovalCheckpointRecord> claimReadyCheckpoint(ApprovalHostType hostType, String hostId,
                                                                String ownerPod, int leaseSeconds, ZonedDateTime now);

    boolean renewCheckpointLease(ApprovalHostType hostType, String hostId, String ownerPod, long epoch, int leaseSeconds);

    List<ToolApprovalCheckpointRecord> findExpiredClaimedCheckpoints(ZonedDateTime now, int limit);

    boolean releaseExpiredClaimToReady(ApprovalHostType hostType, String hostId, long epoch, String error, ZonedDateTime now);

    boolean markExpiredClaimFailed(ApprovalHostType hostType, String hostId, long epoch, String error, ZonedDateTime now);

    int cleanupTerminalCheckpoints(ZonedDateTime olderThan);

    int cleanupExpiredTokens(ZonedDateTime olderThan);

    record HostKey(ApprovalHostType hostType, String hostId) {
    }

    record ApprovalQuery(String expectedApproverId, ToolApprovalStatus status, ApprovalHostType hostType,
                         String agentId, int limit, int offset) {
    }

    record DecisionAudit(String decidedBy, ApprovalChannel channel, String keyId, String tokenId,
                         String ip, String reason, String externalRef) {
    }
}
