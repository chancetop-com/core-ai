package ai.core.server.session.context;

import ai.core.agent.Agent;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.session.ChatMessageService;
import ai.core.session.InProcessAgentSession;
import ai.core.session.context.ContextProjectionOptions;
import ai.core.session.context.SessionContextProjector;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Coordinates live session context recording and structured context restoration on session rebuild.
 *
 * @author xander
 */
public class SessionContextService {
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionContextService.class);

    static SessionContextService forTest(SessionTurnStore turnStore, SessionLlmMessageStore messageStore,
                                         SessionContextViewStore viewStore, SessionContextPayloadStore payloadStore,
                                         ChatMessageService chatMessageService) {
        var service = new SessionContextService();
        service.turnStore = turnStore;
        service.messageStore = messageStore;
        service.viewStore = viewStore;
        service.payloadStore = payloadStore;
        service.chatMessageService = chatMessageService;
        return service;
    }

    @Inject
    SessionTurnStore turnStore;
    @Inject
    SessionLlmMessageStore messageStore;
    @Inject
    SessionContextViewStore viewStore;
    @Inject
    SessionContextPayloadStore payloadStore;
    @Inject
    ChatMessageService chatMessageService;

    public SessionContextRecorder attach(InProcessAgentSession session, String sessionId) {
        var recorder = new SessionContextRecorder(sessionId, session.agent(),
                new SessionContextRecorder.Deps(turnStore, messageStore, viewStore, payloadStore, chatMessageService));
        var compression = session.agent().getCompression();
        if (compression != null) {
            compression.addSnapshotListener(recorder);
        }
        session.onEvent(recorder);
        return recorder;
    }

    public boolean hasStructuredContext(String sessionId) {
        return turnStore != null && turnStore.hasAnyTurns(sessionId);
    }

    public Optional<List<SessionContextProjector.ProjectedMessage>> restoreHistory(Agent agent, String sessionId) {
        if (!hasStructuredContext(sessionId)) {
            return Optional.empty();
        }
        var turns = turnStore.listBySession(sessionId).stream()
                .map(SessionTurnRecord::toContextTurn)
                .toList();
        var messages = messageStore.listBySession(sessionId).stream()
                .map(SessionLlmMessageRecord::toContextMessage)
                .toList();
        var views = viewStore.listBySession(sessionId).stream()
                .map(SessionContextViewRecord::toContextView)
                .toList();
        var projected = SessionContextProjector.projectDetailed(
                turns,
                messages,
                views,
                payloadStore != null ? payloadStore::readPayload : null,
                ContextProjectionOptions.forResume());
        var projectedMessages = projected.stream().map(SessionContextProjector.ProjectedMessage::message).toList();
        var displayHistory = loadDisplayHistory(sessionId);
        agent.restorePersistedState(projectedMessages, displayHistory.isEmpty() ? null : displayHistory);
        LOGGER.info("restored {} structured context messages for session {}", projectedMessages.size(), sessionId);
        return Optional.of(projected);
    }

    public List<Message> projectForkContext(String sessionId) {
        if (!hasStructuredContext(sessionId)) {
            return List.of();
        }
        var turns = turnStore.listBySession(sessionId).stream()
                .map(SessionTurnRecord::toContextTurn)
                .toList();
        var messages = messageStore.listBySession(sessionId).stream()
                .map(SessionLlmMessageRecord::toContextMessage)
                .toList();
        var views = viewStore.listBySession(sessionId).stream()
                .map(SessionContextViewRecord::toContextView)
                .toList();
        return SessionContextProjector.project(
                turns,
                messages,
                views,
                payloadStore != null ? payloadStore::readPayload : null,
                ContextProjectionOptions.forFork(null, true));
    }

    private List<Message> loadDisplayHistory(String sessionId) {
        if (chatMessageService == null) return List.of();
        var records = chatMessageService.history(sessionId);
        if (records == null || records.isEmpty()) return List.of();
        var result = new ArrayList<Message>(records.size());
        for (var record : records) {
            if (record.content == null || record.content.isBlank()) continue;
            var role = "user".equals(record.role) ? RoleType.USER : RoleType.ASSISTANT;
            result.add(Message.of(role, record.content));
        }
        return result;
    }
}
