package ai.core.server.session.context;

import ai.core.agent.Agent;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.ErrorEvent;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.StatusChangeEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.context.CompressionSnapshot;
import ai.core.context.CompressionSnapshotListener;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.session.ChatMessageService;
import ai.core.session.context.MessageSerializer;
import ai.core.session.context.SessionContextProjector;
import ai.core.session.context.SessionContextTurn;
import ai.core.session.context.SessionContextView;
import ai.core.utils.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Records immutable session turns, structured LLM context messages, and compression views for a live server session.
 *
 * @author xander
 */
public class SessionContextRecorder implements AgentEventListener, CompressionSnapshotListener {
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionContextRecorder.class);

    private final String sessionId;
    private final Agent agent;
    private final Deps deps;
    private final SessionTurnStore turnStore;
    private final SessionLlmMessageStore messageStore;
    private final SessionContextViewStore viewStore;
    private final SessionContextPayloadStore payloadStore;
    private final ChatMessageService chatMessageService;

    private final Map<String, PersistedRef> persistedByTrackingId = new HashMap<>();
    private final Set<String> syntheticTrackingIds = new HashSet<>();
    private final Set<String> ignoredTrackingIds = new HashSet<>();
    private final Object lock = new Object();
    private boolean baselineChecked;
    private long nextLlmSeq;
    private boolean llmSeqInitialized;
    private String activeTurnId;
    private Long activeTurnFirstLlmSeq;
    private Long activeTurnLastLlmSeq;
    private boolean activeTurnWriteFailed;

    public SessionContextRecorder(String sessionId, Agent agent, Deps deps) {
        this.sessionId = sessionId;
        this.agent = agent;
        this.deps = deps;
        this.turnStore = deps.turnStore();
        this.messageStore = deps.messageStore();
        this.viewStore = deps.viewStore();
        this.payloadStore = deps.payloadStore();
        this.chatMessageService = deps.chatMessageService();
    }

    public void seedRestoredMessages(List<SessionContextProjector.ProjectedMessage> projected) {
        synchronized (lock) {
            baselineChecked = true;
            if (projected != null) {
                for (var item : projected) {
                    if (item == null || item.message() == null) continue;
                    var trackingId = item.message().ensureContextTrackingId();
                    if (item.sourceMessageId() != null && item.sourceSeq() != null) {
                        persistedByTrackingId.put(trackingId, new PersistedRef(item.sourceMessageId(), item.sourceSeq(), null));
                    } else {
                        syntheticTrackingIds.add(trackingId);
                    }
                }
            }
            pruneTrackingMaps();
        }
    }

    @Override
    public void onStatusChange(StatusChangeEvent event) {
        if (event == null || event.status != SessionStatus.RUNNING) return;
        synchronized (lock) {
            try {
                ensureLegacyBaselineIfNeeded();
                markUntrackedMessagesIgnored();
                openRunningTurn();
            } catch (RuntimeException e) {
                LOGGER.warn("failed to open session context turn, sessionId={}", sessionId, e);
                clearActiveTurn();
            }
        }
    }

    @Override
    public void onCompressed(CompressionSnapshot snapshot) {
        if (snapshot == null) return;
        synchronized (lock) {
            try {
                ensureLegacyBaselineIfNeeded();
                if (activeTurnId != null) {
                    flushNewMessages(activeTurnId);
                }
                var anchor = resolveViewAnchor();
                if (anchor == null) return;
                persistCompressionView(snapshot, anchor);
            } catch (RuntimeException e) {
                if (activeTurnId != null) activeTurnWriteFailed = true;
                LOGGER.warn("failed to persist compression context view, sessionId={}", sessionId, e);
            }
        }
    }

    @Override
    public void onTurnComplete(TurnCompleteEvent event) {
        synchronized (lock) {
            var persistedTurn = chatMessageService != null ? chatMessageService.consumeLastPersistedTurn(sessionId) : null;
            var turnId = activeTurnId;
            if (turnId == null) {
                pruneTrackingMaps();
                return;
            }
            try {
                if (event != null && Boolean.TRUE.equals(event.cancelled)) {
                    invalidateTurnTracking(turnId);
                    markUntrackedMessagesIgnored();
                    turnStore.markTerminal(sessionId, turnId, SessionContextTurn.STATUS_CANCELLED, ZonedDateTime.now());
                } else {
                    completeActiveTurn(turnId, persistedTurn);
                }
            } catch (RuntimeException e) {
                invalidateTurnTracking(turnId);
                markUntrackedMessagesIgnored();
                markFailedQuietly(turnId);
                LOGGER.warn("failed to commit session context turn, sessionId={}, turnId={}", sessionId, turnId, e);
            } finally {
                clearActiveTurn();
                pruneTrackingMaps();
            }
        }
    }

    @Override
    public void onError(ErrorEvent event) {
        synchronized (lock) {
            if (chatMessageService != null) {
                chatMessageService.consumeLastPersistedTurn(sessionId);
            }
            var turnId = activeTurnId;
            if (turnId != null) invalidateTurnTracking(turnId);
            markUntrackedMessagesIgnored();
            if (turnId == null) {
                pruneTrackingMaps();
                return;
            }
            try {
                turnStore.markTerminal(sessionId, turnId, SessionContextTurn.STATUS_FAILED, ZonedDateTime.now());
            } catch (RuntimeException e) {
                LOGGER.warn("failed to mark failed session context turn, sessionId={}, turnId={}", sessionId, turnId, e);
            } finally {
                clearActiveTurn();
                pruneTrackingMaps();
            }
        }
    }

    private void completeActiveTurn(String turnId, ChatMessageService.PersistedTurn persistedTurn) {
        if (activeTurnWriteFailed) {
            invalidateTurnTracking(turnId);
            markUntrackedMessagesIgnored();
            turnStore.markTerminal(sessionId, turnId, SessionContextTurn.STATUS_FAILED, ZonedDateTime.now());
            return;
        }
        flushNewMessages(turnId);
        var agentSeq = persistedTurn != null ? persistedTurn.agentSeq() : null;
        if (agentSeq == null || activeTurnLastLlmSeq == null) {
            invalidateTurnTracking(turnId);
            markUntrackedMessagesIgnored();
            turnStore.markTerminal(sessionId, turnId, SessionContextTurn.STATUS_FAILED, ZonedDateTime.now());
            return;
        }
        var userSeqs = persistedTurn.userSeqs();
        var userSeqsJson = userSeqs == null || userSeqs.isEmpty() ? null : JsonUtil.toJson(userSeqs);
        var completion = new SessionTurnStore.TurnCompletion(
                userSeqsJson, agentSeq, activeTurnFirstLlmSeq, activeTurnLastLlmSeq, ZonedDateTime.now());
        turnStore.markCompleted(sessionId, turnId, completion);
    }

    private void markFailedQuietly(String turnId) {
        try {
            turnStore.markTerminal(sessionId, turnId, SessionContextTurn.STATUS_FAILED, ZonedDateTime.now());
        } catch (RuntimeException e) {
            LOGGER.warn("failed to mark turn failed after commit error, sessionId={}, turnId={}", sessionId, turnId, e);
        }
    }

    private void openRunningTurn() {
        if (activeTurnId != null) {
            turnStore.markTerminal(sessionId, activeTurnId, SessionContextTurn.STATUS_CANCELLED, ZonedDateTime.now());
            clearActiveTurn();
        }
        var turn = new SessionTurnRecord();
        turn.id = UUID.randomUUID().toString();
        turn.sessionId = sessionId;
        turn.turnSeq = turnStore.nextTurnSeq(sessionId);
        turn.status = SessionContextTurn.STATUS_RUNNING;
        turn.createdAt = ZonedDateTime.now();
        turnStore.insert(turn);
        activeTurnId = turn.id;
        activeTurnFirstLlmSeq = null;
        activeTurnLastLlmSeq = null;
        activeTurnWriteFailed = false;
    }

    private void clearActiveTurn() {
        activeTurnId = null;
        activeTurnFirstLlmSeq = null;
        activeTurnLastLlmSeq = null;
        activeTurnWriteFailed = false;
    }

    private void persistCompressionView(CompressionSnapshot snapshot, ViewAnchor anchor) {
        var effectiveSynthetic = new ArrayList<Message>(snapshot.syntheticMessages());
        for (var synthetic : snapshot.syntheticMessages()) {
            if (synthetic != null) syntheticTrackingIds.add(synthetic.ensureContextTrackingId());
        }
        var keptIds = new ArrayList<String>();
        for (var kept : snapshot.keptMessages()) {
            if (kept == null || kept.role == RoleType.SYSTEM) continue;
            var trackingId = kept.ensureContextTrackingId();
            var ref = persistedByTrackingId.get(trackingId);
            if (ref != null) {
                keptIds.add(ref.messageId());
            } else if (syntheticTrackingIds.contains(trackingId)) {
                effectiveSynthetic.add(kept);
            }
        }
        var view = new SessionContextViewRecord();
        view.id = UUID.randomUUID().toString();
        view.sessionId = sessionId;
        view.viewSeq = viewStore.nextViewSeq(sessionId);
        view.afterTurnId = anchor.turnId();
        view.afterLlmSeq = anchor.afterLlmSeq();
        view.viewType = resolveViewType(snapshot.forced());
        view.syntheticMessagesJson = MessageSerializer.toJsonList(effectiveSynthetic);
        view.keptMessageIdsJson = MessageSerializer.toStringListJson(keptIds);
        view.createdAt = ZonedDateTime.now();
        viewStore.insert(view);
    }

    private String resolveViewType(boolean forced) {
        if (activeTurnId == null) return SessionContextView.TYPE_MANUAL_COMPACT;
        return forced ? SessionContextView.TYPE_FORCE_COMPRESSION : SessionContextView.TYPE_AUTO_COMPRESSION;
    }

    private ViewAnchor resolveViewAnchor() {
        if (activeTurnId != null && activeTurnLastLlmSeq != null) {
            return new ViewAnchor(activeTurnId, activeTurnLastLlmSeq);
        }
        var turns = turnStore.listBySession(sessionId);
        for (int i = turns.size() - 1; i >= 0; i--) {
            var turn = turns.get(i);
            if (turn.toContextTurn().isEligibleForProjection()) {
                return new ViewAnchor(turn.id, turn.lastLlmSeq);
            }
        }
        return null;
    }

    private void flushNewMessages(String turnId) {
        var liveMessages = agent.getMessages();
        if (liveMessages == null || liveMessages.isEmpty()) return;
        var pending = new ArrayList<PendingMessage>();
        var records = new ArrayList<SessionLlmMessageRecord>();
        long candidateSeq = currentNextLlmSeq();
        for (var message : liveMessages) {
            if (message == null || message.role == RoleType.SYSTEM) continue;
            var trackingId = message.ensureContextTrackingId();
            if (isTracked(trackingId)) continue;
            long seq = candidateSeq++;
            var record = buildLlmMessageRecord(turnId, seq, message);
            pending.add(new PendingMessage(trackingId, record.id, seq));
            records.add(record);
        }
        if (records.isEmpty()) return;
        messageStore.insertBatch(records);
        nextLlmSeq = candidateSeq;
        for (var item : pending) {
            persistedByTrackingId.put(item.trackingId(), new PersistedRef(item.messageId(), item.seq(), turnId));
            if (activeTurnFirstLlmSeq == null) activeTurnFirstLlmSeq = item.seq();
            activeTurnLastLlmSeq = item.seq();
        }
    }

    private boolean isTracked(String trackingId) {
        return persistedByTrackingId.containsKey(trackingId)
                || syntheticTrackingIds.contains(trackingId)
                || ignoredTrackingIds.contains(trackingId);
    }

    private SessionLlmMessageRecord buildLlmMessageRecord(String turnId, long seq, Message message) {
        var record = new SessionLlmMessageRecord();
        record.id = UUID.randomUUID().toString();
        record.sessionId = sessionId;
        record.turnId = turnId;
        record.seq = seq;
        record.role = message.role;
        record.schemaVersion = SessionLlmMessageRecord.CURRENT_SCHEMA_VERSION;
        var externalized = payloadStore != null
                ? payloadStore.externalizeIfNeeded(sessionId, seq, message)
                : new SessionContextPayloadStore.ExternalizedPayload(MessageSerializer.toJson(message), null);
        record.payloadJson = externalized.payloadJson();
        record.blobRef = externalized.blobRef();
        record.inherited = Boolean.FALSE;
        record.createdAt = ZonedDateTime.now();
        return record;
    }

    private void ensureLegacyBaselineIfNeeded() {
        if (baselineChecked) return;
        if (turnStore.hasAnyTurns(sessionId)) {
            baselineChecked = true;
            return;
        }
        try {
            var materialized = LegacyBaselineMaterializer.materialize(sessionId, deps, this::allocateLlmSeq);
            baselineChecked = true;
            linkLiveMessagesToLegacyBaseline(materialized);
        } catch (RuntimeException e) {
            llmSeqInitialized = false;
            throw e;
        }
    }

    private void linkLiveMessagesToLegacyBaseline(List<LegacyBaselineMaterializer.BaselineMessage> materialized) {
        var live = agent.getMessages();
        if (live == null || live.isEmpty() || materialized.isEmpty()) return;
        int cursor = 0;
        for (var message : live) {
            if (message == null || message.role == RoleType.SYSTEM) continue;
            var trackingId = message.ensureContextTrackingId();
            if (isTracked(trackingId)) continue;
            var matchedIndex = findNextMatchingBaseline(materialized, cursor, message);
            if (matchedIndex >= 0) {
                var match = materialized.get(matchedIndex);
                persistedByTrackingId.put(trackingId, new PersistedRef(match.id(), match.seq(), null));
                cursor = matchedIndex + 1;
            }
        }
    }

    private int findNextMatchingBaseline(List<LegacyBaselineMaterializer.BaselineMessage> materialized,
                                         int startIndex, Message message) {
        var text = message.getJoinedTextContent();
        if (text == null) return -1;
        for (int i = startIndex; i < materialized.size(); i++) {
            var candidate = materialized.get(i);
            if (candidate.role() == message.role && text.equals(candidate.text())) {
                return i;
            }
        }
        return -1;
    }

    private void invalidateTurnTracking(String turnId) {
        var iterator = persistedByTrackingId.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (turnId.equals(entry.getValue().turnId())) {
                ignoredTrackingIds.add(entry.getKey());
                iterator.remove();
            }
        }
    }

    private void markUntrackedMessagesIgnored() {
        var live = agent.getMessages();
        if (live == null) return;
        for (var message : live) {
            if (message == null || message.role == RoleType.SYSTEM) continue;
            var trackingId = message.ensureContextTrackingId();
            if (!persistedByTrackingId.containsKey(trackingId) && !syntheticTrackingIds.contains(trackingId)) {
                ignoredTrackingIds.add(trackingId);
            }
        }
    }

    private void pruneTrackingMaps() {
        var live = agent.getMessages();
        var activeIds = new HashSet<String>();
        if (live != null) {
            for (var message : live) {
                if (message != null && message.contextTrackingId() != null) {
                    activeIds.add(message.contextTrackingId());
                }
            }
        }
        persistedByTrackingId.keySet().retainAll(activeIds);
        syntheticTrackingIds.retainAll(activeIds);
        ignoredTrackingIds.retainAll(activeIds);
    }

    private long allocateLlmSeq() {
        long seq = currentNextLlmSeq();
        nextLlmSeq = seq + 1;
        return seq;
    }

    private long currentNextLlmSeq() {
        if (!llmSeqInitialized) {
            nextLlmSeq = messageStore.nextSeq(sessionId);
            llmSeqInitialized = true;
        }
        return nextLlmSeq;
    }

    public record Deps(SessionTurnStore turnStore, SessionLlmMessageStore messageStore,
                       SessionContextViewStore viewStore, SessionContextPayloadStore payloadStore,
                       ChatMessageService chatMessageService) {
    }

    private record PersistedRef(String messageId, long seq, String turnId) {
    }

    private record PendingMessage(String trackingId, String messageId, long seq) {
    }

    private record ViewAnchor(String turnId, long afterLlmSeq) {
    }
}
