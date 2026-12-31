package ai.core.cli.appserver;

import ai.core.session.InProcessAgentSession;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps per-session {@code APPROVE_SESSION} grants in memory for the lifetime of the running engine,
 * so a session evicted after idle timeout keeps its session approvals when resumed in the same app
 * run without persisting grants across restarts or leaking them into forked sessions.
 *
 * @author xander
 */
final class SessionApprovalMemory {
    private final Map<String, Set<String>> allowedBySession = new ConcurrentHashMap<>();

    void attach(String sessionId, InProcessAgentSession session) {
        var existing = allowedBySession.get(sessionId);
        if (existing != null && !existing.isEmpty()) {
            session.permissions().allowToolsForSession(existing);
        }
        session.permissions().onSessionAllow(tool -> record(sessionId, tool));
    }

    void record(String sessionId, String toolName) {
        if (sessionId == null || toolName == null || toolName.isBlank()) return;
        allowedBySession.computeIfAbsent(sessionId, _ -> ConcurrentHashMap.newKeySet()).add(toolName);
    }

    Set<String> toolsFor(String sessionId) {
        var tools = allowedBySession.get(sessionId);
        return tools == null ? Set.of() : Set.copyOf(tools);
    }

    void remove(String sessionId) {
        if (sessionId != null) allowedBySession.remove(sessionId);
    }
}
