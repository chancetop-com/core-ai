package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationRequest;
import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.api.server.async.AsyncTargetType;
import ai.core.server.apiuser.ApiUserService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.User;
import ai.core.server.messaging.CommandType;
import ai.core.server.messaging.PodRegistry;
import ai.core.server.messaging.RpcClient;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.run.AgentRunStore;
import ai.core.server.user.UserStore;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link AsyncInvocationService}.
 *
 * @author xander
 */
class AsyncInvocationServiceTest {
    @Test
    void rejectsMismatchedIdempotencyHeaderAndBodyRequestId() {
        var harness = harness();
        var request = new AsyncInvocationRequest();
        request.requestId = "req-body";
        request.targetType = AsyncTargetType.AGENT;
        request.targetId = "agent-1";

        var error = assertThrows(BadRequestException.class,
                () -> harness.service.submit(request, "req-header", "api:biz-a", null));

        assertEquals(AsyncErrorCodes.INVALID_REQUEST, error.errorCode());
    }

    @Test
    void isolatesCrossBusinessRunLookupWithNotFound() {
        var harness = harness();
        var inv = invocation("inv-1", "run-1", "api:biz-a", "api:biz-a", AsyncInvocationStatus.RUNNING, "pod-a");
        when(harness.invocationStore.findByRunId("run-1")).thenReturn(Optional.of(inv));

        assertThrows(NotFoundException.class, () -> harness.service.getByRunId("run-1", "api:biz-b", null));
        assertThrows(NotFoundException.class, () -> harness.service.cancel("run-1", "api:biz-b", null));
    }

    @Test
    void managerCanInspectSubUserRunWhileSiblingSubUserCannot() {
        var harness = harness();
        var inv = invocation("inv-1", "run-1", "api:biz-a", "api:sub-1", AsyncInvocationStatus.SUCCEEDED, null);
        when(harness.invocationStore.findByRunId("run-1")).thenReturn(Optional.of(inv));
        when(harness.outboxStore.findLatestStateByInvocationId("inv-1")).thenReturn(Optional.empty());

        var view = harness.service.getByRunId("run-1", "api:biz-a", null);
        assertEquals("run-1", view.runId);

        assertThrows(NotFoundException.class, () -> harness.service.getByRunId("run-1", "api:sub-2", null));
    }

    @Test
    void cancelDispatchesCrossPodRpcWhenRunningOnRemotePod() {
        var harness = harness();
        var running = invocation("inv-1", "run-1", "api:biz-a", "api:biz-a", AsyncInvocationStatus.RUNNING, "pod-remote");
        var cancelRequested = invocation("inv-1", "run-1", "api:biz-a", "api:biz-a", AsyncInvocationStatus.CANCEL_REQUESTED, "pod-remote");
        when(harness.invocationStore.findByRunId("run-1")).thenReturn(Optional.of(running));
        when(harness.invocationStore.requestCancelActive(eq("inv-1"), any())).thenReturn(Boolean.TRUE);
        when(harness.invocationStore.findById("inv-1")).thenReturn(Optional.of(cancelRequested));
        when(harness.outboxStore.findLatestStateByInvocationId("inv-1")).thenReturn(Optional.empty());
        when(harness.rpcClient.newRequestId()).thenReturn("rpc-1");

        var view = harness.service.cancel("run-1", "api:biz-a", null);

        assertEquals(AsyncInvocationStatus.CANCEL_REQUESTED, view.status);
        verify(harness.rpcClient).callToPod(eq("pod-remote"),
                argThat((SessionCommand cmd) -> cmd.type() == CommandType.CANCEL_INVOCATION && "inv-1".equals(cmd.sessionId())),
                eq(Map.class), any(Duration.class));
    }

    private Harness harness() {
        var service = new AsyncInvocationService();
        service.admissionService = mock(AsyncAdmissionService.class);
        service.invocationStore = mock(AsyncInvocationStore.class);
        service.outboxStore = mock(AsyncOutboxStore.class);
        service.worker = mock(AsyncInvocationWorker.class);
        service.userStore = mock(UserStore.class);
        service.permissionService = mock(PermissionService.class);
        service.podRegistry = mock(PodRegistry.class);
        service.rpcClient = mock(RpcClient.class);

        var finalizer = new AsyncInvocationFinalizer();
        finalizer.invocationStore = service.invocationStore;
        finalizer.outboxStore = service.outboxStore;
        finalizer.agentRunStore = mock(AgentRunStore.class);
        finalizer.transactionRunner = BooleanSupplier::getAsBoolean;
        service.finalizer = finalizer;

        when(service.podRegistry.podId()).thenReturn("pod-local");
        when(service.userStore.get("api:biz-a")).thenReturn(Optional.of(apiUser("api:biz-a", null)));
        when(service.userStore.get("api:biz-b")).thenReturn(Optional.of(apiUser("api:biz-b", null)));
        when(service.userStore.get("api:sub-1")).thenReturn(Optional.of(apiUser("api:sub-1", "api:biz-a")));
        when(service.userStore.get("api:sub-2")).thenReturn(Optional.of(apiUser("api:sub-2", "api:biz-a")));

        return new Harness(service, service.invocationStore, service.outboxStore, service.rpcClient);
    }

    private User apiUser(String id, String ownerId) {
        var user = new User();
        user.id = id;
        user.userType = ApiUserService.USER_TYPE_API;
        user.ownerId = ownerId;
        user.status = "active";
        return user;
    }

    private AsyncInvocation invocation(String id, String runId, String businessId, String effectiveId,
                                       AsyncInvocationStatus state, String ownerPod) {
        var inv = new AsyncInvocation();
        inv.id = id;
        inv.runId = runId;
        inv.businessUserId = businessId;
        inv.effectiveUserId = effectiveId;
        inv.requestId = "req-" + id;
        inv.requestHash = "hash";
        inv.targetType = AsyncTargetType.AGENT;
        inv.targetId = "agent-1";
        inv.notifyMode = AsyncNotifyMode.POLL_ONLY;
        inv.state = state;
        inv.stateVersion = 1;
        inv.ownerInstance = ownerPod;
        return inv;
    }

    private record Harness(AsyncInvocationService service, AsyncInvocationStore invocationStore,
                           AsyncOutboxStore outboxStore, RpcClient rpcClient) {
    }
}
