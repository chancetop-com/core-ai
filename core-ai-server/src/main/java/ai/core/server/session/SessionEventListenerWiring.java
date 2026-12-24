package ai.core.server.session;

import ai.core.server.messaging.EventPublisher;
import ai.core.server.messaging.TurnStateRegistry;
import ai.core.server.session.context.SessionContextRecorder;
import ai.core.server.session.context.SessionContextService;
import ai.core.server.web.sse.SseEventBridge;
import ai.core.session.InProcessAgentSession;

/**
 * Wires a rebuilt or newly created session to the listeners that observe it. Extracted from
 * {@link AgentSessionManager} (file-size budget); the ordering is the point — the turn-state listener
 * must be registered before the SSE bridge so the Redis turn key exists before other pods see RUNNING,
 * and it is given the owner so per-user turn accounting works.
 *
 * @author stephen
 */
public final class SessionEventListenerWiring {
    public static SessionContextRecorder attach(InProcessAgentSession session, String sessionId, String userId, Deps deps) {
        if (deps.turnStateRegistry() != null) {
            session.onEvent(deps.turnStateRegistry().listener(sessionId, userId,
                    () -> session.isTurnRunning() || session.hasDeferredWork(), session::hasDeferredWork));
        }
        session.onEvent(deps.chatMessageService().listener(sessionId, session::executedInputIds));
        var recorder = deps.sessionContextService() != null
                ? deps.sessionContextService().attach(session, sessionId)
                : null;
        if (deps.sessionCompletionNotifier() != null) {
            session.onEvent(deps.sessionCompletionNotifier().listener(sessionId));
        }
        if (deps.eventPublisher() != null) {
            session.onEvent(new SseEventBridge(sessionId, deps.eventPublisher()));
        }
        return recorder;
    }

    private SessionEventListenerWiring() {
    }

    public record Deps(TurnStateRegistry turnStateRegistry, ChatMessageService chatMessageService,
                       SessionCompletionNotifier sessionCompletionNotifier, EventPublisher eventPublisher,
                       SessionContextService sessionContextService) {
        public Deps(TurnStateRegistry turnStateRegistry, ChatMessageService chatMessageService,
                    SessionCompletionNotifier sessionCompletionNotifier, EventPublisher eventPublisher) {
            this(turnStateRegistry, chatMessageService, sessionCompletionNotifier, eventPublisher, null);
        }
    }
}
