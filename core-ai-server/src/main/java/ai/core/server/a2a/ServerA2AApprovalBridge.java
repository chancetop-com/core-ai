package ai.core.server.a2a;

import ai.core.a2a.A2ATaskState;
import ai.core.api.a2a.TaskState;
import ai.core.server.approval.ApprovalChannel;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ToolApprovalService;
import ai.core.session.InProcessAgentSession;

import java.util.concurrent.ConcurrentMap;

/**
 * Bridges {@link ServerA2AService} with the host-agnostic {@link ToolApprovalService},
 * enforcing single DB CAS across A2A and Web approval channels and restoring A2A task state
 * after Web/API approval resume.
 *
 * @author Stephen
 */
final class ServerA2AApprovalBridge {
    private final ServerA2AService service;
    private final ToolApprovalService toolApprovalService;

    ServerA2AApprovalBridge(ServerA2AService service, ToolApprovalService toolApprovalService) {
        this.service = service;
        this.toolApprovalService = toolApprovalService;
    }

    boolean tryDecidePendingApproval(A2ATaskState state, String callId, boolean approve, String userId) {
        if (toolApprovalService == null) return false;
        var pending = toolApprovalService.findPendingByHost(ApprovalHostType.SESSION, state.contextId).orElse(null);
        if (pending == null) return false;
        var effectiveUserId = userId != null && !userId.isBlank() ? userId : pending.expectedApproverId;
        var caller = new ToolApprovalService.CallerIdentity(effectiveUserId, false, null, null);
        var cmd = new ToolApprovalService.DecideCommand(approve, null, null, null, null, ApprovalChannel.A2A_REPLY);
        toolApprovalService.decideByHostCall(ApprovalHostType.SESSION, state.contextId, callId, cmd, caller);
        return true;
    }

    void prepareTaskForApprovalResume(String taskId, InProcessAgentSession session,
                                      ConcurrentMap<String, A2ATaskState> tasks,
                                      ConcurrentMap<String, String> activeTaskBySession) {
        if (taskId == null || taskId.isBlank() || session == null) return;
        var state = tasks.get(taskId);
        if (state == null && service.taskRegistry != null) {
            var snap = service.taskRegistry.get(taskId);
            if (snap != null && !snap.isTerminal()) {
                state = new A2ATaskState(taskId, session.id(), session);
                var adapter = new ServerA2AEventAdapter(state, ServerA2ATaskOptions.empty(),
                        service.taskRegistry, service.eventRelay, service.sessionManager);
                state.attachEventListener(adapter);
                tasks.put(taskId, state);
            }
        }
        if (state != null && !state.isTerminal()) {
            activeTaskBySession.put(session.id(), taskId);
            state.setState(TaskState.WORKING);
            state.clearAwait();
            service.saveTask(state);
        }
    }

    void failTaskForApproval(String taskId, String errorMessage,
                             ConcurrentMap<String, A2ATaskState> tasks,
                             ConcurrentMap<String, String> activeTaskBySession) {
        if (taskId == null || taskId.isBlank()) return;
        var state = tasks.get(taskId);
        if (state != null && !state.isTerminal()) {
            service.fail(state, new RuntimeException(errorMessage));
            activeTaskBySession.remove(state.contextId, taskId);
            return;
        }
        if (service.taskRegistry != null) {
            var snap = service.taskRegistry.get(taskId);
            if (snap != null && !snap.isTerminal()) {
                snap.state = TaskState.FAILED;
                snap.errorMessage = errorMessage;
                service.taskRegistry.save(snap);
            }
        }
    }

    void cancelPendingSessionApproval(String sessionId) {
        if (toolApprovalService == null || sessionId == null) return;
        var now = toolApprovalService.now();
        if (toolApprovalService.database != null) {
            try (var tx = toolApprovalService.database.beginTransaction()) {
                toolApprovalService.cancelPendingInCurrentTransaction(
                        ApprovalHostType.SESSION, sessionId, "A2A task cancelled", now);
                tx.commit();
            }
        } else {
            toolApprovalService.cancelPendingInCurrentTransaction(
                    ApprovalHostType.SESSION, sessionId, "A2A task cancelled", now);
        }
    }
}
