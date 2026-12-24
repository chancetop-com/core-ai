package ai.core.server.session.fork;

import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.ChatSession;
import ai.core.server.messaging.TurnStateRegistry;
import ai.core.server.messaging.TurnStateRegistry.TurnLiveness;
import ai.core.server.session.ChatMessageQuery;
import ai.core.server.session.ChatMessageStore;
import ai.core.server.session.context.SessionTurnRecord;
import ai.core.server.session.context.SessionTurnStore;
import ai.core.session.context.SessionContextTurn;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;

import java.util.List;

/**
 * Resolves the fork anchor turn and display message boundary for structured and legacy sessions.
 *
 * @author xander
 */
final class SessionForkAnchorResolver {
    static final int MAX_FORK_DISPLAY_MESSAGES = 50_000;

    private final SessionTurnStore turnStore;
    private final ChatMessageStore chatMessageStore;
    private final TurnStateRegistry turnStateRegistry;

    SessionForkAnchorResolver(SessionTurnStore turnStore, ChatMessageStore chatMessageStore,
                              TurnStateRegistry turnStateRegistry) {
        this.turnStore = turnStore;
        this.chatMessageStore = chatMessageStore;
        this.turnStateRegistry = turnStateRegistry;
    }

    AnchorResolution resolve(ChatSession source, Long requestedSeq) {
        var turns = turnStore.listBySession(source.id);
        boolean sourceRunning = isSourceRunning(source.id, turns);
        if (turns.isEmpty()) {
            return resolveLegacyAnchor(source.id, requestedSeq, sourceRunning);
        }
        return resolveStructuredAnchor(source.id, turns, requestedSeq, sourceRunning);
    }

    List<ChatMessage> loadDisplayMessages(String sessionId, Long maxSeq) {
        var query = new ChatMessageQuery();
        query.sessionId = sessionId;
        query.maxSeq = maxSeq;
        query.ascending = true;
        query.limit = MAX_FORK_DISPLAY_MESSAGES;
        return chatMessageStore.find(query);
    }

    private AnchorResolution resolveStructuredAnchor(String sourceId, List<SessionTurnRecord> turns,
                                                     Long requestedSeq, boolean sourceRunning) {
        if (requestedSeq != null) {
            return resolveExplicitStructuredAnchor(sourceId, turns, requestedSeq, sourceRunning);
        }
        SessionTurnRecord latest = null;
        for (int i = turns.size() - 1; i >= 0; i--) {
            var candidate = turns.get(i);
            if (candidate.toContextTurn().isEligibleForProjection() && candidate.displayAgentSeq != null) {
                latest = candidate;
                break;
            }
        }
        if (latest == null) {
            if (sourceRunning) throw new ConflictException("source session has no completed turn yet");
            throw new BadRequestException("source session has no completed agent response to fork");
        }
        return new AnchorResolution(latest, latest.displayAgentSeq, sourceRunning, turns);
    }

    private AnchorResolution resolveExplicitStructuredAnchor(String sourceId, List<SessionTurnRecord> turns,
                                                             long requestedSeq, boolean sourceRunning) {
        var displayMsg = findDisplayMessageBySeq(sourceId, requestedSeq);
        if (displayMsg == null || !"agent".equals(displayMsg.role)) {
            throw new BadRequestException("up_to_message_seq must reference an agent response message");
        }
        var matchingTurn = findTurnForAgentSeq(turns, requestedSeq);
        if (matchingTurn != null) {
            if (Boolean.TRUE.equals(matchingTurn.rewound) || !SessionContextTurn.STATUS_COMPLETED.equals(matchingTurn.status)) {
                throw new ConflictException("cannot fork from a running, failed, cancelled, or rewound turn");
            }
            boolean subBaseline = Boolean.TRUE.equals(matchingTurn.isLegacyBaseline)
                    && matchingTurn.displayAgentSeq != null && requestedSeq < matchingTurn.displayAgentSeq;
            return new AnchorResolution(subBaseline ? null : matchingTurn, requestedSeq, false, turns);
        }
        if (sourceRunning) {
            throw new ConflictException("target turn is still running");
        }
        throw new BadRequestException("up_to_message_seq does not match a completed turn");
    }

    private AnchorResolution resolveLegacyAnchor(String sourceId, Long requestedSeq, boolean sourceRunning) {
        var allMessages = loadDisplayMessages(sourceId, null);
        if (requestedSeq != null) {
            var match = allMessages.stream().filter(m -> requestedSeq.equals(m.seq)).findFirst().orElse(null);
            if (match == null || !"agent".equals(match.role)) {
                throw new BadRequestException("up_to_message_seq must reference an agent response message");
            }
            return new AnchorResolution(null, requestedSeq, false, List.of());
        }
        ChatMessage latestAgent = null;
        for (int i = allMessages.size() - 1; i >= 0; i--) {
            if ("agent".equals(allMessages.get(i).role) && allMessages.get(i).seq != null) {
                latestAgent = allMessages.get(i);
                break;
            }
        }
        if (latestAgent == null) {
            if (sourceRunning) throw new ConflictException("source session has no completed turn yet");
            throw new BadRequestException("source session has no completed agent response to fork");
        }
        return new AnchorResolution(null, latestAgent.seq, sourceRunning, List.of());
    }

    private boolean isSourceRunning(String sessionId, List<SessionTurnRecord> turns) {
        if (turnStateRegistry != null && turnStateRegistry.liveness(sessionId) != TurnLiveness.NOT_RUNNING) {
            return true;
        }
        return turns.stream().anyMatch(t -> SessionContextTurn.STATUS_RUNNING.equals(t.status));
    }

    private SessionTurnRecord findTurnForAgentSeq(List<SessionTurnRecord> turns, long requestedSeq) {
        for (var turn : turns) {
            if (turn.displayAgentSeq != null && turn.displayAgentSeq == requestedSeq) {
                return turn;
            }
        }
        for (var turn : turns) {
            if (Boolean.TRUE.equals(turn.isLegacyBaseline) && turn.displayAgentSeq != null
                    && requestedSeq <= turn.displayAgentSeq) {
                return turn;
            }
        }
        return null;
    }

    private ChatMessage findDisplayMessageBySeq(String sessionId, long seq) {
        var query = new ChatMessageQuery();
        query.sessionId = sessionId;
        query.maxSeq = seq;
        query.ascending = false;
        query.limit = 1;
        var rows = chatMessageStore.find(query);
        if (rows.isEmpty() || !Long.valueOf(seq).equals(rows.getFirst().seq)) return null;
        return rows.getFirst();
    }

    record AnchorResolution(SessionTurnRecord anchorTurn, long forkedFromMessageSeq,
                            boolean truncatedActiveTurn, List<SessionTurnRecord> sourceTurns) { }
}
