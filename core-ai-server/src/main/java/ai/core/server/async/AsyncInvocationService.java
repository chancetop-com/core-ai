package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationAcceptedResponse;
import ai.core.api.server.async.AsyncInvocationRequest;
import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncRunView;
import ai.core.api.server.async.ListAsyncRunsRequest;
import ai.core.api.server.async.ListAsyncRunsResponse;
import ai.core.server.apiuser.ApiUserService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.approval.ToolApprovalViewMapper;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.messaging.PodRegistry;
import ai.core.server.messaging.RpcClient;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Objects;

/**
 * Application service backing the {@code /api/async/v1/*} HTTP endpoints, enforcing strict
 * business-level isolation and coordinating cross-pod cancellation.
 *
 * @author xander
 */
public class AsyncInvocationService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AsyncInvocationService.class);
    private static final Duration CANCEL_RPC_TIMEOUT = Duration.ofSeconds(5);

    private static AsyncInvocationStatus parseStatusFilter(String status) {
        if (status == null || status.isBlank()) return null;
        try {
            return AsyncInvocationStatus.valueOf(status.trim());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("invalid async status: " + status, AsyncErrorCodes.INVALID_REQUEST, e);
        }
    }

    @Inject
    AsyncAdmissionService admissionService;
    @Inject
    AsyncInvocationStore invocationStore;
    @Inject
    AsyncOutboxStore outboxStore;
    @Inject
    AsyncInvocationFinalizer finalizer;
    @Inject
    AsyncInvocationWorker worker;
    @Inject
    UserStore userStore;
    @Inject
    PermissionService permissionService;
    @Inject
    PodRegistry podRegistry;
    @Inject
    RpcClient rpcClient;

    private volatile ToolApprovalService toolApprovalService;
    private volatile PublicUrlConfiguration publicUrlConfiguration;

    public void setToolApproval(ToolApprovalService toolApprovalService, PublicUrlConfiguration publicUrlConfiguration) {
        this.toolApprovalService = toolApprovalService;
        this.publicUrlConfiguration = publicUrlConfiguration;
    }

    public AsyncInvocationAcceptedResponse submit(AsyncInvocationRequest request, String idempotencyHeader,
                                                  String callerUserId, String delegatorUserId) {
        var requestId = resolveRequestId(request.requestId, idempotencyHeader);
        var scope = resolveCallerScope(callerUserId, delegatorUserId);
        var command = new AsyncAdmissionService.AdmissionCommand(
                AsyncAdmissionService.SOURCE_HTTP,
                scope.businessUserId(),
                scope.effectiveUserId(),
                request.schemaVersion,
                requestId,
                request.correlationId,
                request.targetType,
                request.targetId,
                request.targetName,
                request.input,
                request.attachments,
                request.notifyMode,
                request.timeoutSeconds,
                request.deadlineAt,
                request.metadata);
        var result = admissionService.submit(command);
        if (!result.deduplicated()) {
            worker.wakePoller();
        }
        var invocation = result.invocation();
        var response = new AsyncInvocationAcceptedResponse();
        response.invocationId = invocation.id;
        response.requestId = invocation.requestId;
        response.runId = invocation.runId;
        response.status = invocation.state;
        response.notifyMode = invocation.notifyMode;
        response.deduplicated = result.deduplicated();
        return response;
    }

    public ListAsyncRunsResponse list(ListAsyncRunsRequest request, String callerUserId, String delegatorUserId) {
        var scope = resolveCallerScope(callerUserId, delegatorUserId);
        var status = parseStatusFilter(request.status);
        int limit = request.limit != null ? request.limit : 20;
        var effectiveFilter = scope.subUserScoped() ? scope.effectiveUserId() : null;
        var items = invocationStore.list(scope.businessUserId(), effectiveFilter, request.correlationId, status, limit);
        var total = invocationStore.count(scope.businessUserId(), effectiveFilter, request.correlationId, status);

        var response = new ListAsyncRunsResponse();
        response.runs = items.stream().map(this::toView).toList();
        response.total = total;
        return response;
    }

    public AsyncRunView getByRunId(String runId, String callerUserId, String delegatorUserId) {
        var invocation = invocationStore.findByRunId(runId)
                .orElseThrow(() -> notFound(runId));
        ensureVisible(invocation, callerUserId, delegatorUserId);
        return toView(invocation);
    }

    public AsyncRunView getByRequestId(String requestId, String callerUserId, String delegatorUserId) {
        var scope = resolveCallerScope(callerUserId, delegatorUserId);
        var invocation = invocationStore.findByIdempotencyKey(scope.businessUserId(), scope.effectiveUserId(), requestId)
                .orElseThrow(() -> notFound(requestId));
        return toView(invocation);
    }

    public AsyncRunView cancel(String runId, String callerUserId, String delegatorUserId) {
        var invocation = invocationStore.findByRunId(runId)
                .orElseThrow(() -> notFound(runId));
        ensureVisible(invocation, callerUserId, delegatorUserId);
        return toView(cancelInvocation(invocation));
    }

    public boolean cancelManagedRunById(String runId) {
        var invocation = invocationStore.findByRunId(runId).orElse(null);
        if (invocation == null) return false;
        cancelInvocation(invocation);
        return true;
    }

    public AsyncInvocation cancelInvocation(AsyncInvocation invocation) {
        var current = invocation;
        if (current.isTerminal()) return current;
        var now = ZonedDateTime.now();
        if (current.state == AsyncInvocationStatus.QUEUED) {
            if (finalizer.finalizeQueuedCancel(current, now)) {
                return current;
            }
            current = invocationStore.findById(current.id).orElse(current);
            if (current.isTerminal()) return current;
        }
        if (current.state == AsyncInvocationStatus.WAITING_APPROVAL) {
            if (finalizer.finalizeWaitingApprovalCancel(current, now, toolApprovalService)) {
                return current;
            }
            current = invocationStore.findById(current.id).orElse(current);
            if (current.isTerminal()) return current;
        }
        if (current.state == AsyncInvocationStatus.LEASED || current.state == AsyncInvocationStatus.RUNNING) {
            invocationStore.requestCancelActive(current.id, now);
            current = invocationStore.findById(current.id).orElse(current);
        }
        if (current.state == AsyncInvocationStatus.CANCEL_REQUESTED && current.ownerInstance != null) {
            notifyOwnerCancel(current);
        }
        return current;
    }

    private void notifyOwnerCancel(AsyncInvocation invocation) {
        var localPodId = podRegistry != null ? podRegistry.podId() : "local";
        if (localPodId.equals(invocation.ownerInstance)) {
            worker.cancelLocal(invocation.id);
            return;
        }
        if (rpcClient == null) return;
        try {
            var command = SessionCommand.cancelInvocation(invocation.id, invocation.runId, rpcClient.newRequestId());
            rpcClient.callToPod(invocation.ownerInstance, command, Map.class, CANCEL_RPC_TIMEOUT);
        } catch (RuntimeException e) {
            LOGGER.warn("best-effort cross-pod cancel rpc failed, lease renewal will enforce cancel, invocationId={}, owner={}",
                    invocation.id, invocation.ownerInstance, e);
        }
    }

    private String resolveRequestId(String bodyRequestId, String headerKey) {
        var body = bodyRequestId != null && !bodyRequestId.isBlank() ? bodyRequestId.trim() : null;
        var header = headerKey != null && !headerKey.isBlank() ? headerKey.trim() : null;
        if (body != null && header != null && !body.equals(header)) {
            throw new BadRequestException("Idempotency-Key header does not match request_id",
                    AsyncErrorCodes.INVALID_REQUEST);
        }
        var resolved = body != null ? body : header;
        if (resolved == null) {
            throw new BadRequestException("request_id is required", AsyncErrorCodes.INVALID_REQUEST);
        }
        return resolved;
    }

    private CallerScope resolveCallerScope(String callerUserId, String delegatorUserId) {
        if (delegatorUserId != null && !delegatorUserId.isBlank()) {
            return new CallerScope(delegatorUserId, callerUserId, true, false);
        }
        var user = userStore.get(callerUserId).orElse(null);
        if (user != null && ApiUserService.USER_TYPE_API.equals(user.userType)) {
            if (user.ownerId != null && !user.ownerId.isBlank()) {
                return new CallerScope(user.ownerId, user.id, true, false);
            }
            return new CallerScope(user.id, user.id, false, false);
        }
        boolean internalAdmin = permissionService.hasInternalPermission(callerUserId, PermissionCodes.AGENT_MANAGE);
        return new CallerScope(callerUserId, callerUserId, false, internalAdmin);
    }

    private void ensureVisible(AsyncInvocation invocation, String callerUserId, String delegatorUserId) {
        var scope = resolveCallerScope(callerUserId, delegatorUserId);
        if (scope.internalAdmin()) return;
        if (!Objects.equals(scope.businessUserId(), invocation.businessUserId)) {
            throw notFound(invocation.runId != null ? invocation.runId : invocation.id);
        }
        if (scope.subUserScoped() && !Objects.equals(scope.effectiveUserId(), invocation.effectiveUserId)) {
            throw notFound(invocation.runId != null ? invocation.runId : invocation.id);
        }
    }

    private AsyncRunView toView(AsyncInvocation invocation) {
        var latestOutboxState = outboxStore.findLatestStateByInvocationId(invocation.id).orElse(null);
        var notificationStatus = AsyncViewMapper.resolveNotificationStatus(invocation, latestOutboxState);
        var view = AsyncViewMapper.toRunView(invocation, notificationStatus);
        if (invocation.state == AsyncInvocationStatus.WAITING_APPROVAL && invocation.runId != null && toolApprovalService != null) {
            toolApprovalService.findPendingByHost(ApprovalHostType.AGENT_RUN, invocation.runId).ifPresent(pending ->
                    view.pendingApproval = ToolApprovalViewMapper.toPendingView(pending, publicUrlConfiguration, null));
        }
        return view;
    }

    private NotFoundException notFound(String id) {
        return new NotFoundException("async invocation not found, id=" + id, AsyncErrorCodes.NOT_FOUND);
    }

    private record CallerScope(String businessUserId, String effectiveUserId, boolean subUserScoped, boolean internalAdmin) {
    }
}
