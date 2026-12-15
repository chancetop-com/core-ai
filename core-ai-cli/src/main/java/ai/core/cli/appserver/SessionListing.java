package ai.core.cli.appserver;

import ai.core.agent.subagent.SubagentPersistenceKeys;
import ai.core.session.SessionPersistence;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Session-list pagination: running turns lead the list by turn start, saved sessions keep their order,
 * and a live session without a snapshot stays listed until its first save lands.
 *
 * @author stephen
 */
final class SessionListing {
    private static final int DEFAULT_LIST_LIMIT = 50;
    private static final int MAX_LIST_LIMIT = 200;

    static ObjectNode list(EngineBootstrap bootstrap, SessionTitleResolver titleResolver,
                           Map<String, EngineSession> sessions, ObjectNode params) {
        int offset = Math.max(0, Params.intParam(params, "cursor", 0));
        int limit = Math.max(1, Math.min(Params.intParam(params, "limit", DEFAULT_LIST_LIMIT), MAX_LIST_LIMIT));
        var saved = runningTurnsFirst(bootstrap.sessionManager.listSessions(), runningSince(sessions));
        var all = unsavedFirst(liveActivity(sessions), saved);
        int end = Math.min(offset + limit, all.size());
        var page = offset < end ? all.subList(offset, end) : List.<SessionPersistence.SessionInfo>of();
        var node = Params.object();
        var array = node.putArray("sessions");
        for (var info : page) {
            array.add(titleResolver.summary(info));
        }
        if (end < all.size()) {
            node.put("nextCursor", String.valueOf(end));
        }
        return node;
    }

    /**
     * A running turn is a session's newest activity, but its snapshot only takes a new date when the
     * turn saves: running sessions lead the list by turn start, the rest keep their saved order.
     */
    static List<SessionPersistence.SessionInfo> runningTurnsFirst(List<SessionPersistence.SessionInfo> infos,
                                                                  Map<String, Long> runningSince) {
        if (runningSince.isEmpty()) return infos;
        var ordered = new ArrayList<>(infos);
        ordered.sort(Comparator.comparingLong((SessionPersistence.SessionInfo info) ->
                runningSince.getOrDefault(info.id(), Long.MIN_VALUE)).reversed());
        return ordered;
    }

    private static Map<String, Long> runningSince(Map<String, EngineSession> sessions) {
        var running = new HashMap<String, Long>();
        for (var session : sessions.values()) {
            if (session.running()) running.put(session.id(), session.turnStartedAt());
        }
        return running;
    }

    /**
     * A session whose first turn has not reached its first save point has no snapshot, so persistence
     * cannot list it; its live engine session keeps it listed, newest activity first, until the save lands.
     */
    static List<SessionPersistence.SessionInfo> unsavedFirst(Map<String, Long> liveActivity,
                                                             List<SessionPersistence.SessionInfo> saved) {
        if (liveActivity.isEmpty()) return saved;
        var savedIds = new HashSet<String>();
        for (var info : saved) savedIds.add(info.id());
        var unsaved = new ArrayList<SessionPersistence.SessionInfo>();
        for (var entry : liveActivity.entrySet()) {
            if (savedIds.contains(entry.getKey())) continue;
            unsaved.add(new SessionPersistence.SessionInfo(entry.getKey(), Instant.ofEpochMilli(entry.getValue())));
        }
        if (unsaved.isEmpty()) return saved;
        unsaved.sort(Comparator.comparing(SessionPersistence.SessionInfo::lastModified).reversed());
        var all = new ArrayList<SessionPersistence.SessionInfo>(unsaved.size() + saved.size());
        all.addAll(unsaved);
        all.addAll(saved);
        return all;
    }

    private static Map<String, Long> liveActivity(Map<String, EngineSession> sessions) {
        if (sessions.isEmpty()) return Map.of();
        var activity = new HashMap<String, Long>();
        for (var session : sessions.values()) {
            var id = session.id();
            if (id.contains(SubagentPersistenceKeys.THREAD_INFIX) || !session.started()) continue;
            activity.put(id, session.lastActivityAt());
        }
        return activity;
    }

    private SessionListing() {
    }
}
