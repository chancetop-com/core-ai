package ai.core.cli.acp;

import ai.core.agent.Agent;
import ai.core.api.server.session.AgentEvent;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.cli.ui.ApprovalQuestion;
import ai.core.session.FileSessionPersistence;
import ai.core.session.PermissionGate;
import ai.core.session.ServerPermissionLifecycle;
import ai.core.session.SessionLock;
import ai.core.session.ToolPermissionStore;
import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * @param currentContext how to reach the editor about the prompt that runs now
 */
record AcpSession(Agent agent, String sessionId,
                  AtomicReference<SyncPromptContext> currentContext,
                  FileSessionPersistence persistence,
                  SessionLock lock,
                  AcpSessionRecorder recorder,
                  AcpPromptQueue prompts) {
    private static final Logger LOGGER = LoggerFactory.getLogger(AcpSession.class);

    /** Puts the session together: the agent asks the editor before it runs a tool, and what it does is recorded. */
    static AcpSession of(Agent agent, FileSessionPersistence persistence, SessionLock lock, AcpSessionRecorder recorder,
                         boolean autoApproveAll, ToolPermissionStore allowedTools) {
        var sessionId = recorder.sessionId();
        var session = new AcpSession(agent, sessionId, new AtomicReference<>(), persistence, lock, recorder,
                new AcpPromptQueue(agent::resetCancellation, agent::cancel));
        var gate = new PermissionGate();
        agent.addLifecycle(new ServerPermissionLifecycle(sessionId, event -> session.onToolEvent(event, gate), gate,
                autoApproveAll, allowedTools, ServerPermissionLifecycle.toolTypesOf(agent)));
        return session;
    }

    /**
     * Runs what a stop has to break off, such as a call to the model. Saving stays outside of it: the stop
     * interrupts this thread, and that must not break what is still to be written.
     */
    <T> T stoppable(Supplier<T> work) {
        var release = agent.getCancellationToken().bindThread(Thread.currentThread());
        try {
            return work.get();
        } finally {
            release.run();
            Thread.interrupted();
        }
    }

    private void onToolEvent(AgentEvent event, PermissionGate gate) {
        recorder.onEvent(event);
        if (!(event instanceof ToolApprovalRequestEvent request)) return;
        var context = currentContext.get();
        if (context == null) LOGGER.warn("No ACP context available, denying tool: {}", request.toolName);
        var allowed = context != null && context.askPermission(ApprovalQuestion.of(request).permissionText());
        var decision = allowed ? ApprovalDecision.APPROVE : ApprovalDecision.DENY;
        recorder.approval(request.callId, decision);
        gate.respond(request.callId, decision);
    }
}
