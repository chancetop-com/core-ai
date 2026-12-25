package ai.core.server.approval;

import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe in-memory {@link ToolApprovalStore} fake for unit and concurrency tests.
 *
 * @author Stephen
 */
public final class InMemoryToolApprovalStore implements ToolApprovalStore {
    public final Map<String, ToolApprovalRecord> approvals = new ConcurrentHashMap<>();
    public final Map<String, ToolApprovalTokenRecord> tokens = new ConcurrentHashMap<>();
    public final Map<HostKey, ToolApprovalCheckpointRecord> checkpoints = new ConcurrentHashMap<>();
    private final Object lock = new Object();

    @Override
    public void insertApproval(ToolApprovalRecord approval) {
        synchronized (lock) {
            boolean hasPending = approvals.values().stream().anyMatch(a ->
                    a.status == ToolApprovalStatus.PENDING && a.hostType == approval.hostType
                            && Objects.equals(a.hostId, approval.hostId));
            if (hasPending) {
                throw new IllegalStateException("duplicate pending approval for host=" + approval.hostId);
            }
            approvals.put(approval.approvalId, approval);
        }
    }

    @Override
    public Optional<ToolApprovalRecord> findApproval(String approvalId) {
        return Optional.ofNullable(approvals.get(approvalId));
    }

    @Override
    public Optional<ToolApprovalRecord> findPendingByHost(ApprovalHostType hostType, String hostId) {
        return approvals.values().stream()
                .filter(a -> a.status == ToolApprovalStatus.PENDING && a.hostType == hostType && Objects.equals(a.hostId, hostId))
                .findFirst();
    }

    @Override
    public Optional<ToolApprovalRecord> findPendingByHostAndCall(ApprovalHostType hostType, String hostId, String callId) {
        return approvals.values().stream()
                .filter(a -> a.status == ToolApprovalStatus.PENDING && a.hostType == hostType
                        && Objects.equals(a.hostId, hostId) && Objects.equals(a.callId, callId))
                .findFirst();
    }

    @Override
    public List<ToolApprovalRecord> findByHost(ApprovalHostType hostType, String hostId) {
        return approvals.values().stream()
                .filter(a -> a.hostType == hostType && Objects.equals(a.hostId, hostId))
                .sorted(Comparator.comparing((ToolApprovalRecord a) -> a.createdAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    @Override
    public List<ToolApprovalRecord> listApprovals(ApprovalQuery query) {
        int limit = query.limit() <= 0 ? 50 : Math.min(query.limit(), 200);
        int offset = Math.max(query.offset(), 0);
        return approvals.values().stream()
                .filter(a -> matches(a, query))
                .sorted(Comparator.comparing((ToolApprovalRecord a) -> a.createdAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .skip(offset).limit(limit).toList();
    }

    @Override
    public long countApprovals(ApprovalQuery query) {
        return approvals.values().stream().filter(a -> matches(a, query)).count();
    }

    @Override
    public boolean decidePending(String approvalId, ToolApprovalStatus newStatus,
                                 ToolExecutionState newExecutionState, DecisionAudit audit, ZonedDateTime now) {
        synchronized (lock) {
            var record = approvals.get(approvalId);
            if (record == null || record.status != ToolApprovalStatus.PENDING) return false;
            if (record.waitExpiresAt != null && !record.waitExpiresAt.isAfter(now)) return false;
            record.status = newStatus;
            record.executionState = newExecutionState;
            record.decidedBy = audit.decidedBy();
            record.decidedChannel = audit.channel();
            record.decidedKeyId = audit.keyId();
            record.decidedTokenId = audit.tokenId();
            record.decidedIp = audit.ip();
            record.decisionReason = audit.reason();
            record.decisionExternalRef = audit.externalRef();
            record.decidedAt = now;
            record.updatedAt = now;
            return true;
        }
    }

    @Override
    public boolean expirePending(String approvalId, ZonedDateTime now) {
        synchronized (lock) {
            var record = approvals.get(approvalId);
            if (record == null || record.status != ToolApprovalStatus.PENDING) return false;
            if (record.waitExpiresAt == null || record.waitExpiresAt.isAfter(now)) return false;
            record.status = ToolApprovalStatus.EXPIRED;
            record.executionState = ToolExecutionState.SKIPPED;
            record.decidedChannel = ApprovalChannel.SYSTEM_EXPIRY;
            record.decidedAt = now;
            record.updatedAt = now;
            return true;
        }
    }

    @Override
    public boolean cancelPendingByHost(ApprovalHostType hostType, String hostId, String reason, ZonedDateTime now) {
        synchronized (lock) {
            var pending = findPendingByHost(hostType, hostId).orElse(null);
            if (pending == null) return false;
            pending.status = ToolApprovalStatus.CANCELLED;
            pending.executionState = ToolExecutionState.SKIPPED;
            pending.decidedChannel = ApprovalChannel.SYSTEM_CANCEL;
            pending.decisionReason = reason;
            pending.decidedAt = now;
            pending.updatedAt = now;
            return true;
        }
    }

    @Override
    public boolean markExecutionStarting(String approvalId, ZonedDateTime now) {
        synchronized (lock) {
            var record = approvals.get(approvalId);
            if (record == null || record.status != ToolApprovalStatus.APPROVED || record.executionState != ToolExecutionState.NOT_STARTED) {
                return false;
            }
            record.executionState = ToolExecutionState.EXECUTING;
            record.executionStartedAt = now;
            record.updatedAt = now;
            return true;
        }
    }

    @Override
    public boolean markExecutionFinished(String approvalId, ZonedDateTime now) {
        synchronized (lock) {
            var record = approvals.get(approvalId);
            if (record == null || record.executionState != ToolExecutionState.EXECUTING) return false;
            record.executionState = ToolExecutionState.EXECUTED;
            record.executedAt = now;
            record.updatedAt = now;
            return true;
        }
    }

    @Override
    public boolean markExecutionUnknown(String approvalId, String error, ZonedDateTime now) {
        synchronized (lock) {
            var record = approvals.get(approvalId);
            if (record == null || record.executionState != ToolExecutionState.EXECUTING) return false;
            record.executionState = ToolExecutionState.EXECUTION_UNKNOWN;
            record.executionError = error;
            record.updatedAt = now;
            return true;
        }
    }

    @Override
    public boolean markExecutionSkipped(String approvalId, String error, ZonedDateTime now) {
        synchronized (lock) {
            var record = approvals.get(approvalId);
            if (record == null || record.executionState != ToolExecutionState.NOT_STARTED) return false;
            record.executionState = ToolExecutionState.SKIPPED;
            record.executionError = error;
            record.updatedAt = now;
            return true;
        }
    }

    @Override
    public List<ToolApprovalRecord> findExpiredPendingApprovals(ZonedDateTime now, int limit) {
        return approvals.values().stream()
                .filter(a -> a.status == ToolApprovalStatus.PENDING && a.waitExpiresAt != null && !a.waitExpiresAt.isAfter(now))
                .limit(limit).toList();
    }

    @Override
    public void insertToken(ToolApprovalTokenRecord token) {
        synchronized (lock) {
            tokens.put(token.tokenId, token);
        }
    }

    @Override
    public Optional<ToolApprovalTokenRecord> findTokenByHash(String tokenHash) {
        return tokens.values().stream().filter(t -> Objects.equals(t.tokenHash, tokenHash)).findFirst();
    }

    @Override
    public long countActiveTokens(String approvalId, ZonedDateTime now) {
        return tokens.values().stream()
                .filter(t -> Objects.equals(t.approvalId, approvalId) && t.isActive(now))
                .count();
    }

    @Override
    public boolean consumeToken(String tokenId, ZonedDateTime now) {
        synchronized (lock) {
            var token = tokens.get(tokenId);
            if (token == null || !token.isActive(now)) return false;
            token.consumedAt = now;
            return true;
        }
    }

    @Override
    public int revokeAllActiveTokens(String approvalId, ZonedDateTime now) {
        synchronized (lock) {
            int count = 0;
            for (var token : tokens.values()) {
                if (token.consumedAt == null && token.revokedAt == null && Objects.equals(token.approvalId, approvalId)) {
                    token.revokedAt = now;
                    count++;
                }
            }
            return count;
        }
    }

    @Override
    public void upsertCheckpoint(ToolApprovalCheckpointRecord checkpoint) {
        synchronized (lock) {
            checkpoints.put(new HostKey(checkpoint.hostType, checkpoint.hostId), checkpoint);
        }
    }

    @Override
    public Optional<ToolApprovalCheckpointRecord> findCheckpoint(ApprovalHostType hostType, String hostId) {
        return Optional.ofNullable(checkpoints.get(new HostKey(hostType, hostId)));
    }

    @Override
    public boolean markCheckpointReady(ApprovalHostType hostType, String hostId, String approvalId, ZonedDateTime now) {
        synchronized (lock) {
            var cp = checkpoints.get(new HostKey(hostType, hostId));
            if (cp == null || cp.resumeState != CheckpointResumeState.WAITING || !Objects.equals(cp.approvalId, approvalId)) {
                return false;
            }
            cp.resumeState = CheckpointResumeState.READY;
            cp.updatedAt = now;
            return true;
        }
    }

    @Override
    public boolean markCheckpointTerminal(ApprovalHostType hostType, String hostId, CheckpointResumeState state,
                                          String lastError, ZonedDateTime now) {
        synchronized (lock) {
            var cp = checkpoints.get(new HostKey(hostType, hostId));
            if (cp == null) return false;
            if (cp.resumeState != CheckpointResumeState.WAITING && cp.resumeState != CheckpointResumeState.READY
                    && cp.resumeState != CheckpointResumeState.CLAIMED) {
                return false;
            }
            cp.resumeState = state;
            cp.resumeOwnerPod = null;
            cp.resumeLeaseUntil = null;
            cp.lastError = lastError;
            cp.updatedAt = now;
            return true;
        }
    }

    @Override
    public List<HostKey> findReadyCheckpoints(int limit) {
        return checkpoints.values().stream()
                .filter(cp -> cp.resumeState == CheckpointResumeState.READY && cp.invocationId == null)
                .map(cp -> new HostKey(cp.hostType, cp.hostId))
                .limit(limit).toList();
    }

    @Override
    public Optional<ToolApprovalCheckpointRecord> claimReadyCheckpoint(ApprovalHostType hostType, String hostId,
                                                                       String ownerPod, int leaseSeconds, ZonedDateTime now) {
        synchronized (lock) {
            var cp = checkpoints.get(new HostKey(hostType, hostId));
            if (cp == null || cp.resumeState != CheckpointResumeState.READY || cp.invocationId != null) return Optional.empty();
            cp.resumeState = CheckpointResumeState.CLAIMED;
            cp.resumeOwnerPod = ownerPod;
            cp.resumeLeaseUntil = now.plusSeconds(leaseSeconds);
            cp.resumeEpoch = (cp.resumeEpoch != null ? cp.resumeEpoch : 0L) + 1L;
            cp.resumeAttempts = (cp.resumeAttempts != null ? cp.resumeAttempts : 0) + 1;
            cp.updatedAt = now;
            return Optional.of(cp);
        }
    }

    @Override
    public boolean renewCheckpointLease(ApprovalHostType hostType, String hostId, String ownerPod, long epoch, int leaseSeconds) {
        synchronized (lock) {
            var cp = checkpoints.get(new HostKey(hostType, hostId));
            if (cp == null || cp.resumeState != CheckpointResumeState.CLAIMED
                    || !Objects.equals(cp.resumeOwnerPod, ownerPod) || !Objects.equals(cp.resumeEpoch, epoch)) {
                return false;
            }
            cp.resumeLeaseUntil = ZonedDateTime.now().plusSeconds(leaseSeconds);
            return true;
        }
    }

    @Override
    public List<ToolApprovalCheckpointRecord> findExpiredClaimedCheckpoints(ZonedDateTime now, int limit) {
        return checkpoints.values().stream()
                .filter(cp -> cp.resumeState == CheckpointResumeState.CLAIMED && cp.invocationId == null
                        && cp.resumeLeaseUntil != null && !cp.resumeLeaseUntil.isAfter(now))
                .limit(limit).toList();
    }

    @Override
    public boolean releaseExpiredClaimToReady(ApprovalHostType hostType, String hostId, long epoch, String error, ZonedDateTime now) {
        synchronized (lock) {
            var cp = checkpoints.get(new HostKey(hostType, hostId));
            if (cp == null || cp.resumeState != CheckpointResumeState.CLAIMED || !Objects.equals(cp.resumeEpoch, epoch)) return false;
            cp.resumeState = CheckpointResumeState.READY;
            cp.resumeOwnerPod = null;
            cp.resumeLeaseUntil = null;
            cp.lastError = error;
            cp.updatedAt = now;
            return true;
        }
    }

    @Override
    public boolean markExpiredClaimFailed(ApprovalHostType hostType, String hostId, long epoch, String error, ZonedDateTime now) {
        synchronized (lock) {
            var cp = checkpoints.get(new HostKey(hostType, hostId));
            if (cp == null || cp.resumeState != CheckpointResumeState.CLAIMED || !Objects.equals(cp.resumeEpoch, epoch)) return false;
            cp.resumeState = CheckpointResumeState.FAILED;
            cp.resumeOwnerPod = null;
            cp.resumeLeaseUntil = null;
            cp.lastError = error;
            cp.updatedAt = now;
            return true;
        }
    }

    @Override
    public int cleanupTerminalCheckpoints(ZonedDateTime olderThan) {
        synchronized (lock) {
            int cleaned = 0;
            for (var cp : checkpoints.values()) {
                var approval = approvals.get(cp.approvalId);
                if (approval != null && approval.status == ToolApprovalStatus.PENDING) continue;
                boolean terminal = cp.resumeState == CheckpointResumeState.COMPLETED
                        || cp.resumeState == CheckpointResumeState.FAILED
                        || cp.resumeState == CheckpointResumeState.CANCELLED;
                if (terminal && cp.updatedAt != null && cp.updatedAt.isBefore(olderThan)) {
                    cp.agentPersistenceJson = "{}";
                    cp.harnessStateJson = "{}";
                    cp.definitionSnapshotJson = "{}";
                    cp.pendingCallJson = "{}";
                    cp.remainingCallsJson = "[]";
                    cp.attachmentsJson = null;
                    cleaned++;
                }
            }
            return cleaned;
        }
    }

    @Override
    public int cleanupExpiredTokens(ZonedDateTime olderThan) {
        synchronized (lock) {
            var toDelete = tokens.values().stream()
                    .filter(t -> isTokenOlderThan(t, olderThan))
                    .map(t -> t.tokenId).toList();
            toDelete.forEach(tokens::remove);
            return toDelete.size();
        }
    }

    private boolean isTokenOlderThan(ToolApprovalTokenRecord t, ZonedDateTime olderThan) {
        return t.expiresAt != null && t.expiresAt.isBefore(olderThan)
                || t.consumedAt != null && t.consumedAt.isBefore(olderThan)
                || t.revokedAt != null && t.revokedAt.isBefore(olderThan);
    }

    private boolean matches(ToolApprovalRecord a, ApprovalQuery q) {
        if (q.status() != null && q.status() != a.status) return false;
        if (q.hostType() != null && q.hostType() != a.hostType) return false;
        if (q.expectedApproverId() != null && !Objects.equals(q.expectedApproverId(), a.expectedApproverId)) return false;
        return q.agentId() == null || Objects.equals(q.agentId(), a.agentId);
    }
}
