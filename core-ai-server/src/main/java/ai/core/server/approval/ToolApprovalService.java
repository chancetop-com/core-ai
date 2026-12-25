package ai.core.server.approval;

import ai.core.server.apiuser.PermissionService;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.async.AsyncInvocationStore;
import ai.core.server.domain.RunStatus;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.run.AgentRunStore;
import core.framework.db.Database;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import core.framework.web.exception.UnauthorizedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Host-agnostic approval orchestration service managing approval lifecycle, Q2/Channel-B
 * authorization, multi-token capability URL issuance, and transactional state transitions.
 *
 * @author Stephen
 */
public class ToolApprovalService {
    public static final int DEFAULT_TOKEN_TTL_SECONDS = 86400;
    public static final int MIN_TOKEN_TTL_SECONDS = 300;
    public static final int MAX_TOKEN_TTL_SECONDS = 604800;
    public static final int MAX_ACTIVE_TOKENS = 10;
    public static final int MAX_EXTERNAL_REF_LENGTH = 256;
    private static final Logger LOGGER = LoggerFactory.getLogger(ToolApprovalService.class);

    @Inject
    public Database database;
    @Inject
    public ToolApprovalStore store;
    @Inject
    public AgentRunStore agentRunStore;
    @Inject
    public PermissionService permissionService;
    @Inject
    public PublicUrlConfiguration publicUrlConfiguration;

    public Clock clock = Clock.systemUTC();
    private volatile AsyncInvocationStore asyncInvocationStore;
    private volatile Runnable resumeWakeCallback;
    private volatile Runnable asyncPollerWakeCallback;

    public void setAsyncInvocationStore(AsyncInvocationStore asyncInvocationStore) {
        this.asyncInvocationStore = asyncInvocationStore;
    }

    public void setResumeWakeCallback(Runnable resumeWakeCallback) {
        this.resumeWakeCallback = resumeWakeCallback;
    }

    public void setAsyncPollerWakeCallback(Runnable asyncPollerWakeCallback) {
        this.asyncPollerWakeCallback = asyncPollerWakeCallback;
    }

    public ZonedDateTime now() {
        return ZonedDateTime.now(clock);
    }

    public String approvalPageUrl(String approvalId) {
        return publicUrlConfiguration != null
                ? publicUrlConfiguration.toolApprovalPageUrl(approvalId)
                : "/approvals/" + approvalId;
    }

    public String capabilityUrl(String approvalId, String rawToken) {
        return publicUrlConfiguration != null
                ? publicUrlConfiguration.toolApprovalCapabilityUrl(approvalId, rawToken)
                : "/approvals/" + approvalId + "#t=" + rawToken;
    }

    public void parkInCurrentTransaction(ToolApprovalRecord approval, ToolApprovalCheckpointRecord checkpoint) {
        store.insertApproval(approval);
        store.upsertCheckpoint(checkpoint);
    }

    public Optional<ToolApprovalRecord> findPendingByHost(ApprovalHostType hostType, String hostId) {
        return store.findPendingByHost(hostType, hostId);
    }

    public List<ToolApprovalRecord> findByHost(ApprovalHostType hostType, String hostId) {
        return store.findByHost(hostType, hostId);
    }

    public ToolApprovalRecord getForViewer(String approvalId, CallerIdentity caller) {
        var record = requireApproval(approvalId);
        ensureCanRead(record, caller);
        return record;
    }

    public ListResult listInbox(CallerIdentity caller, ToolApprovalStatus status, ApprovalHostType hostType,
                                String agentId, int limit, int offset) {
        requireAuthenticated(caller);
        var effectiveStatus = status != null ? status : ToolApprovalStatus.PENDING;
        var query = new ToolApprovalStore.ApprovalQuery(caller.userId(), effectiveStatus, hostType, agentId, limit, offset);
        return new ListResult(store.listApprovals(query), store.countApprovals(query));
    }

    public ToolApprovalRecord preview(String approvalId, String rawToken, CallerIdentity caller) {
        requireHumanSession(caller);
        var record = requireApproval(approvalId);
        if (!caller.userId().equals(record.expectedApproverId)) {
            throw ToolApprovalException.approverMismatch();
        }
        if (rawToken != null && !rawToken.isBlank()) {
            validateTokenForPreview(record, rawToken, now());
        }
        return record;
    }

    public IssuedCapabilityUrl issueCapabilityUrl(String approvalId, CallerIdentity caller,
                                                  boolean rotate, Integer requestedTtlSeconds, String channel) {
        requireAuthenticated(caller);
        var record = requireApproval(approvalId);
        ensureCanDecide(record, caller);
        if (record.status != ToolApprovalStatus.PENDING) {
            throw ToolApprovalException.alreadyDecided(record.status.name());
        }
        int ttl = resolveTokenTtl(requestedTtlSeconds);
        var issuedAt = now();
        var expiresAt = issuedAt.plusSeconds(ttl);
        var rawToken = ToolApprovalTokenCrypto.generateRawToken();
        var tokenRecord = new ToolApprovalTokenRecord();
        tokenRecord.tokenId = "tok_" + UUID.randomUUID();
        tokenRecord.approvalId = record.approvalId;
        tokenRecord.tokenHash = ToolApprovalTokenCrypto.sha256Hex(rawToken);
        tokenRecord.issuedBy = caller.userId();
        tokenRecord.issuedChannel = channel;
        tokenRecord.expiresAt = expiresAt;
        tokenRecord.createdAt = issuedAt;

        inTransaction(() -> {
            if (rotate) {
                store.revokeAllActiveTokens(record.approvalId, issuedAt);
            } else {
                long active = store.countActiveTokens(record.approvalId, issuedAt);
                if (active >= MAX_ACTIVE_TOKENS) {
                    throw ToolApprovalException.tokenLimitExceeded(MAX_ACTIVE_TOKENS);
                }
            }
            store.insertToken(tokenRecord);
        });
        return new IssuedCapabilityUrl(
                capabilityUrl(record.approvalId, rawToken),
                approvalPageUrl(record.approvalId),
                tokenRecord.tokenId,
                expiresAt,
                record.waitExpiresAt
        );
    }

    public IssuedCapabilityUrl issueSyncCallCapabilityUrl(ToolApprovalRecord record) {
        int ttl = DEFAULT_TOKEN_TTL_SECONDS;
        var issuedAt = now();
        var expiresAt = issuedAt.plusSeconds(ttl);
        var rawToken = ToolApprovalTokenCrypto.generateRawToken();
        var tokenRecord = new ToolApprovalTokenRecord();
        tokenRecord.tokenId = "tok_" + UUID.randomUUID();
        tokenRecord.approvalId = record.approvalId;
        tokenRecord.tokenHash = ToolApprovalTokenCrypto.sha256Hex(rawToken);
        tokenRecord.issuedBy = record.initiatorUserId;
        tokenRecord.issuedChannel = "SYNC_CALL";
        tokenRecord.expiresAt = expiresAt;
        tokenRecord.createdAt = issuedAt;
        inTransaction(() -> {
            long active = store.countActiveTokens(record.approvalId, issuedAt);
            if (active < MAX_ACTIVE_TOKENS) {
                store.insertToken(tokenRecord);
            }
        });
        return new IssuedCapabilityUrl(
                capabilityUrl(record.approvalId, rawToken),
                approvalPageUrl(record.approvalId),
                tokenRecord.tokenId,
                expiresAt,
                record.waitExpiresAt
        );
    }

    public DecisionResult decide(String approvalId, DecideCommand command, CallerIdentity caller) {
        requireAuthenticated(caller);
        validateExternalRef(command.externalRef());
        var record = requireApproval(approvalId);
        ensureCanDecide(record, caller);
        if (command.expectedArgsSha256() != null && !command.expectedArgsSha256().isBlank()
                && !ToolApprovalTokenCrypto.constantTimeEquals(command.expectedArgsSha256(), record.argsSha256)) {
            throw ToolApprovalException.argsDigestMismatch();
        }
        return executeDecision(record, command, caller);
    }

    public DecisionResult decideByHostCall(ApprovalHostType hostType, String hostId, String callId,
                                           DecideCommand command, CallerIdentity caller) {
        requireAuthenticated(caller);
        validateExternalRef(command.externalRef());
        var record = store.findPendingByHostAndCall(hostType, hostId, callId)
                .orElseThrow(() -> new NotFoundException("pending approval not found for host=" + hostId + ", callId=" + callId));
        ensureCanDecide(record, caller);
        if (command.expectedArgsSha256() != null && !command.expectedArgsSha256().isBlank()
                && !ToolApprovalTokenCrypto.constantTimeEquals(command.expectedArgsSha256(), record.argsSha256)) {
            throw ToolApprovalException.argsDigestMismatch();
        }
        return executeDecision(record, command, caller);
    }

    public boolean cancelPendingInCurrentTransaction(ApprovalHostType hostType, String hostId, String reason, ZonedDateTime now) {
        var pending = store.findPendingByHost(hostType, hostId).orElse(null);
        if (pending == null) return false;
        boolean cancelled = store.cancelPendingByHost(hostType, hostId, reason, now);
        if (cancelled) {
            store.markCheckpointTerminal(hostType, hostId, CheckpointResumeState.CANCELLED, reason, now);
            store.revokeAllActiveTokens(pending.approvalId, now);
        }
        return cancelled;
    }

    public boolean canUserDecide(ToolApprovalRecord record, CallerIdentity caller) {
        if (caller == null || caller.userId() == null) return false;
        if (caller.humanSession()) {
            return caller.userId().equals(record.expectedApproverId);
        }
        return caller.userId().equals(record.expectedApproverId)
                || permissionService != null && permissionService.ownsApiUser(caller.userId(), record.expectedApproverId);
    }

    public boolean canUserReadHost(ApprovalHostType hostType, String hostId, CallerIdentity caller) {
        requireAuthenticated(caller);
        if (isAdminReader(caller)) return true;
        if (hostType == ApprovalHostType.AGENT_RUN && agentRunStore != null) {
            var run = agentRunStore.get(hostId).orElse(null);
            if (run != null) {
                return caller.userId().equals(run.userId)
                        || permissionService != null && permissionService.ownsApiUser(caller.userId(), run.userId);
            }
        }
        return store.findByHost(hostType, hostId).stream().anyMatch(r -> canUserDecide(r, caller));
    }

    private DecisionResult executeDecision(ToolApprovalRecord record, DecideCommand command, CallerIdentity caller) {
        var decidedAt = now();
        var newStatus = command.approve() ? ToolApprovalStatus.APPROVED : ToolApprovalStatus.REJECTED;
        var newExecState = command.approve() ? ToolExecutionState.NOT_STARTED : ToolExecutionState.SKIPPED;
        var resolvedChannel = resolveChannel(command, caller);
        var wakeAsync = new boolean[]{false};
        var wakeDispatcher = new boolean[]{false};

        inTransaction(() -> {
            verifyHostActiveBeforeDecision(record);
            String tokenId = consumeOptionalToken(record, command.rawToken(), decidedAt);
            var audit = new ToolApprovalStore.DecisionAudit(
                    caller.userId(), resolvedChannel, caller.keyId(), tokenId,
                    caller.clientIp(), command.reason(), command.externalRef());
            boolean updated = store.decidePending(record.approvalId, newStatus, newExecState, audit, decidedAt);
            if (!updated) {
                var latest = store.findApproval(record.approvalId).orElse(record);
                throw ToolApprovalException.alreadyDecided(latest.status.name());
            }
            store.revokeAllActiveTokens(record.approvalId, decidedAt);
            if (record.invocationId != null && asyncInvocationStore != null) {
                var cp = store.findCheckpoint(record.hostType, record.hostId).orElse(null);
                long pauseSeconds = cp != null && cp.pausedAt != null
                        ? Math.max(0L, Duration.between(cp.pausedAt, decidedAt).getSeconds()) : 0L;
                asyncInvocationStore.requeueFromWaitingApproval(record.invocationId, pauseSeconds, decidedAt);
                wakeAsync[0] = true;
            } else {
                store.markCheckpointReady(record.hostType, record.hostId, record.approvalId, decidedAt);
                wakeDispatcher[0] = true;
            }
        });

        if (wakeAsync[0] && asyncPollerWakeCallback != null) asyncPollerWakeCallback.run();
        if (wakeDispatcher[0] && resumeWakeCallback != null) resumeWakeCallback.run();
        LOGGER.info("tool approval decided, approvalId={}, hostType={}, hostId={}, status={}, channel={}, externalRef={}",
                record.approvalId, record.hostType, record.hostId, newStatus, resolvedChannel, command.externalRef());
        return new DecisionResult(record.approvalId, newStatus, newExecState, decidedAt, command.externalRef(), true);
    }

    private void verifyHostActiveBeforeDecision(ToolApprovalRecord record) {
        if (record.hostType == ApprovalHostType.AGENT_RUN && agentRunStore != null) {
            var run = agentRunStore.get(record.hostId).orElse(null);
            if (run != null && run.status != RunStatus.WAITING_APPROVAL) {
                throw ToolApprovalException.alreadyDecided(run.status.name());
            }
        }
    }

    private String consumeOptionalToken(ToolApprovalRecord record, String rawToken, ZonedDateTime now) {
        if (rawToken == null || rawToken.isBlank()) return null;
        var hash = ToolApprovalTokenCrypto.sha256Hex(rawToken);
        var token = store.findTokenByHash(hash)
                .filter(t -> record.approvalId.equals(t.approvalId))
                .orElseThrow(() -> ToolApprovalException.tokenInvalid("Invalid approval capability token"));
        if (token.isExpired(now)) {
            throw ToolApprovalException.tokenExpired(record.status.name(), approvalPageUrl(record.approvalId), true);
        }
        if (token.consumedAt != null || token.revokedAt != null || !store.consumeToken(token.tokenId, now)) {
            throw ToolApprovalException.tokenInvalid("Approval capability token has already been used or revoked");
        }
        return token.tokenId;
    }

    private void validateTokenForPreview(ToolApprovalRecord record, String rawToken, ZonedDateTime now) {
        var hash = ToolApprovalTokenCrypto.sha256Hex(rawToken);
        var token = store.findTokenByHash(hash)
                .filter(t -> record.approvalId.equals(t.approvalId))
                .orElseThrow(() -> ToolApprovalException.tokenInvalid("Invalid approval capability token"));
        if (token.isExpired(now)) {
            throw ToolApprovalException.tokenExpired(record.status.name(), approvalPageUrl(record.approvalId),
                    record.status == ToolApprovalStatus.PENDING);
        }
        if (token.consumedAt != null || token.revokedAt != null) {
            throw ToolApprovalException.tokenInvalid("Approval capability token has already been used or revoked");
        }
    }

    private ApprovalChannel resolveChannel(DecideCommand command, CallerIdentity caller) {
        if (command.overrideChannel() != null) return command.overrideChannel();
        if (caller.humanSession()) {
            return command.rawToken() != null && !command.rawToken().isBlank()
                    ? ApprovalChannel.CAPABILITY_URL_AUTHED : ApprovalChannel.USER_SESSION;
        }
        return ApprovalChannel.API_KEY;
    }

    private void ensureCanRead(ToolApprovalRecord record, CallerIdentity caller) {
        requireAuthenticated(caller);
        if (canUserDecide(record, caller) || isAdminReader(caller)) return;
        throw ToolApprovalException.approverMismatch();
    }

    private void ensureCanDecide(ToolApprovalRecord record, CallerIdentity caller) {
        if (canUserDecide(record, caller)) return;
        throw ToolApprovalException.approverMismatch();
    }

    private boolean isAdminReader(CallerIdentity caller) {
        if (permissionService == null || caller.userId() == null) return false;
        return permissionService.isAdmin(caller.userId())
                || permissionService.hasInternalPermission(caller.userId(), PermissionCodes.AGENT_MANAGE);
    }

    private void requireAuthenticated(CallerIdentity caller) {
        if (caller == null || caller.userId() == null || caller.userId().isBlank()) {
            throw new UnauthorizedException("authentication required");
        }
    }

    private void requireHumanSession(CallerIdentity caller) {
        requireAuthenticated(caller);
        if (!caller.humanSession()) {
            throw new ForbiddenException("browser login session required for approval preview");
        }
    }

    private ToolApprovalRecord requireApproval(String approvalId) {
        return store.findApproval(approvalId)
                .orElseThrow(() -> new NotFoundException("tool approval not found, id=" + approvalId));
    }

    private int resolveTokenTtl(Integer requested) {
        if (requested == null) return DEFAULT_TOKEN_TTL_SECONDS;
        if (requested < MIN_TOKEN_TTL_SECONDS || requested > MAX_TOKEN_TTL_SECONDS) {
            throw new BadRequestException("token_ttl_seconds must be between "
                    + MIN_TOKEN_TTL_SECONDS + " and " + MAX_TOKEN_TTL_SECONDS, "INVALID_TOKEN_TTL");
        }
        return requested;
    }

    private void validateExternalRef(String externalRef) {
        if (externalRef != null && externalRef.length() > MAX_EXTERNAL_REF_LENGTH) {
            throw new BadRequestException("external_ref exceeds max length " + MAX_EXTERNAL_REF_LENGTH, "INVALID_EXTERNAL_REF");
        }
    }

    private void inTransaction(Runnable work) {
        if (database == null) {
            work.run();
            return;
        }
        try (var tx = database.beginTransaction()) {
            work.run();
            tx.commit();
        }
    }

    public record CallerIdentity(String userId, boolean humanSession, String keyId, String clientIp) {
    }

    public record DecideCommand(boolean approve, String reason, String externalRef, String rawToken,
                                String expectedArgsSha256, ApprovalChannel overrideChannel) {
    }

    public record DecisionResult(String approvalId, ToolApprovalStatus status, ToolExecutionState executionState,
                                 ZonedDateTime decidedAt, String decisionExternalRef, boolean resumeTriggered) {
    }

    public record IssuedCapabilityUrl(String authUrl, String approvalPageUrl, String tokenId,
                                      ZonedDateTime tokenExpiresAt, ZonedDateTime waitExpiresAt) {
    }

    public record ListResult(List<ToolApprovalRecord> items, long total) {
    }
}
