package ai.core.cli.appserver;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.SessionLoadState;
import ai.core.session.SessionManager;
import ai.core.session.SessionPersistence;
import ai.core.session.SessionTitle;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Resolves the display title for a session from its rename sidecar, its snapshot and its live agent. */
final class SessionTitleResolver {
    private static final int MAX_TITLE_CHARS = 160;

    private static String truncate(String text, int max) {
        var oneLine = text.replaceAll("[\\r\\n]+", " ");
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max - 3) + "...";
    }

    private static String stateName(SessionLoadState state) {
        return state.name().toLowerCase(Locale.ROOT);
    }

    private final SessionTitleStore titles;
    private final SessionAgentStore agents;
    private final SessionManager sessionManager;
    private final Map<String, EngineSession> sessions;
    private final Map<String, CachedTitle> titleCache = new ConcurrentHashMap<>();

    SessionTitleResolver(SessionTitleStore titles, SessionAgentStore agents, SessionManager sessionManager,
                         Map<String, EngineSession> sessions) {
        this.titles = titles;
        this.agents = agents;
        this.sessionManager = sessionManager;
        this.sessions = sessions;
    }

    ObjectNode summary(SessionPersistence.SessionInfo info) {
        var node = Params.object();
        var title = resolvedTitle(info);
        node.put("sessionId", info.id());
        node.put("title", title.text());
        node.put("state", stateName(title.state()));
        node.put("updatedAt", info.lastModified().toString());
        var live = sessions.get(info.id());
        node.put("status", live != null && live.running() ? "running" : "idle");
        agents.agent(info.id()).ifPresent(agent -> node.put("agent", agent));
        return node;
    }

    /** Title for the schedules page: renamed sidecar first, then the first user message. */
    String sessionTitle(String sessionId) {
        if (sessionId == null) return null;
        var renamed = titles.title(sessionId);
        if (renamed.isPresent()) return renamed.get();
        var parsed = sessionManager.title(sessionId);
        if (parsed.text() != null && !parsed.text().isBlank()) {
            return truncate(parsed.text().strip(), MAX_TITLE_CHARS);
        }
        return parsed.state() == SessionLoadState.OK ? null : sessionId;
    }

    void invalidate(String sessionId) {
        titleCache.remove(sessionId);
    }

    private SessionTitle resolvedTitle(SessionPersistence.SessionInfo info) {
        var cached = titleCache.get(info.id());
        if (cached != null && cached.updatedAt().equals(info.lastModified())) {
            return new SessionTitle(cached.text(), cached.state());
        }
        var renamed = titles.title(info.id());
        var parsed = sessionManager.title(info.id());
        var live = sessions.get(info.id());
        var text = renamed.orElseGet(() -> titleText(info.id(), parsed, live));
        var state = live != null && parsed.state() != SessionLoadState.OK ? SessionLoadState.OK : parsed.state();
        titleCache.put(info.id(), new CachedTitle(info.lastModified(), text, state));
        return new SessionTitle(text, state);
    }

    private String titleText(String sessionId, SessionTitle parsed, EngineSession live) {
        if (parsed.text() != null && !parsed.text().isBlank()) return truncate(parsed.text().strip(), MAX_TITLE_CHARS);
        var unsaved = firstUserMessage(live);
        return unsaved == null ? sessionId : truncate(unsaved, MAX_TITLE_CHARS);
    }

    /** A session with no snapshot yet still holds its first user message in the live agent. */
    private String firstUserMessage(EngineSession session) {
        if (session == null) return null;
        try {
            for (var message : List.copyOf(session.agent().getHistory())) {
                if (message.role == RoleType.USER) return textOf(message);
            }
            for (var message : List.copyOf(session.agent().getMessages())) {
                if (message.role == RoleType.USER) return textOf(message);
            }
        } catch (ConcurrentModificationException e) {
            return null;
        }
        return null;
    }

    private String textOf(Message message) {
        var content = message.getTextContent();
        return content == null || content.isBlank() ? null : content.strip();
    }

    private record CachedTitle(Instant updatedAt, String text, SessionLoadState state) {
    }
}
