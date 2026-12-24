package ai.core.session.transcript;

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
import ai.core.session.InProcessAgentSession;
import ai.core.session.context.ContextProjectionOptions;
import ai.core.session.context.SessionContextProjector;
import ai.core.session.context.SessionContextView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Records immutable local LLM context logs ({@code .llm.jsonl}) for CLI, desktop, and ACP sessions.
 *
 * @author xander
 */
public final class LlmContextLogRecorder implements AgentEventListener, CompressionSnapshotListener, AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(LlmContextLogRecorder.class);

    public static Long committedTranscriptEventSeq(Path sessionsDir, String sessionId) {
        if (!SessionSnapshotReader.hasRecoverableLlmLog(sessionsDir, sessionId)) {
            return null;
        }
        return SessionSnapshotReader.readLlmLog(sessionsDir, sessionId).lastCommittedEventSeq();
    }

    public static LlmContextLogRecorder attach(Path sessionsDir, String sessionId, InProcessAgentSession session,
                                               TranscriptRecorder transcriptRecorder, boolean loadExisting) {
        var recorder = attachToAgent(sessionsDir, sessionId, session.agent(), transcriptRecorder, loadExisting);
        session.onEvent(recorder);
        return recorder;
    }

    public static LlmContextLogRecorder attachToAgent(Path sessionsDir, String sessionId, Agent agent,
                                                      TranscriptRecorder transcriptRecorder, boolean loadExisting) {
        var recorder = new LlmContextLogRecorder(sessionsDir, sessionId, agent, transcriptRecorder);
        if (loadExisting) {
            recorder.reconcileOnLoad();
        }
        var compression = agent.getCompression();
        if (compression != null) compression.addSnapshotListener(recorder);
        return recorder;
    }

    public static Optional<List<SessionContextProjector.ProjectedMessage>> restoreIntoAgent(Path sessionsDir,
                                                                                            String sessionId,
                                                                                            Agent agent) {
        if (!SessionSnapshotReader.hasRecoverableLlmLog(sessionsDir, sessionId)) {
            return Optional.empty();
        }
        var snapshot = SessionSnapshotReader.readLlmLog(sessionsDir, sessionId);
        var projected = SessionContextProjector.projectDetailed(
                snapshot.turns(), snapshot.messages(), snapshot.views(),
                snapshot::readBlob, ContextProjectionOptions.forResume());
        LlmContextLogReconciler.applyProjectedToAgent(agent, agent.getMessages(), projected);
        return Optional.of(projected);
    }

    private final Path sessionsDir;
    private final String sessionId;
    private final Agent agent;
    private final TranscriptRecorder transcriptRecorder;

    private final Map<String, PersistedRef> persistedByTrackingId = new HashMap<>();
    private final Set<String> syntheticTrackingIds = new HashSet<>();
    private final Set<String> ignoredTrackingIds = new HashSet<>();
    private final Object lock = new Object();
    private LlmContextLogStore store;
    private boolean baselineChecked;
    private String activeTurnId;
    private Long activeTurnFirstSeq;
    private Long activeTurnLastSeq;
    private boolean activeTurnWriteFailed;

    public LlmContextLogRecorder(Path sessionsDir, String sessionId, Agent agent, TranscriptRecorder transcriptRecorder) {
        this.sessionsDir = sessionsDir;
        this.sessionId = sessionId;
        this.agent = agent;
        this.transcriptRecorder = transcriptRecorder;
    }

    public void seedRestoredMessages(List<SessionContextProjector.ProjectedMessage> projected) {
        seedRestoredMessages(projected, Map.of());
    }

    public void seedRestoredMessages(List<SessionContextProjector.ProjectedMessage> projected,
                                     Map<String, String> turnIdByMessageId) {
        synchronized (lock) {
            baselineChecked = true;
            persistedByTrackingId.clear();
            syntheticTrackingIds.clear();
            ignoredTrackingIds.clear();
            if (projected != null) {
                for (var item : projected) {
                    if (item == null || item.message() == null) continue;
                    var trackingId = item.message().ensureContextTrackingId();
                    if (item.sourceMessageId() != null && item.sourceSeq() != null) {
                        var turnId = turnIdByMessageId != null ? turnIdByMessageId.get(item.sourceMessageId()) : null;
                        persistedByTrackingId.put(trackingId, new PersistedRef(item.sourceMessageId(), item.sourceSeq(), turnId));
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
                activeTurnId = UUID.randomUUID().toString();
                activeTurnFirstSeq = null;
                activeTurnLastSeq = null;
                activeTurnWriteFailed = false;
            } catch (RuntimeException e) {
                LOGGER.warn("failed to start local llm context turn, sessionId={}", sessionId, e);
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
                LOGGER.warn("failed to append local compression view, sessionId={}", sessionId, e);
            }
        }
    }

    @Override
    public void onTurnComplete(TurnCompleteEvent event) {
        synchronized (lock) {
            var turnId = activeTurnId;
            if (turnId == null) {
                pruneTrackingMaps();
                return;
            }
            try {
                if (event != null && Boolean.TRUE.equals(event.cancelled)) {
                    invalidateTurnTracking(turnId);
                    markUntrackedMessagesIgnored();
                } else {
                    commitActiveTurn(turnId);
                }
            } catch (RuntimeException e) {
                invalidateTurnTracking(turnId);
                markUntrackedMessagesIgnored();
                LOGGER.warn("failed to commit local llm context turn, sessionId={}, turnId={}", sessionId, turnId, e);
            } finally {
                clearActiveTurn();
                pruneTrackingMaps();
            }
        }
    }

    @Override
    public void onError(ErrorEvent event) {
        synchronized (lock) {
            if (activeTurnId != null) invalidateTurnTracking(activeTurnId);
            markUntrackedMessagesIgnored();
            clearActiveTurn();
            pruneTrackingMaps();
        }
    }

    public boolean rewindRemovedMessages(List<Message> removedMessages) {
        synchronized (lock) {
            if (removedMessages == null || removedMessages.isEmpty()) return false;
            try {
                var targetTurnIds = collectRemovedTurnIds(removedMessages);
                if (targetTurnIds.isEmpty()) {
                    pruneTrackingMaps();
                    return false;
                }
                for (var turnId : targetTurnIds) {
                    openOrGetStore().appendTurnRewind(turnId);
                }
                reprojectAfterRewind();
                return true;
            } catch (RuntimeException e) {
                LOGGER.warn("failed to rewind local llm context log, sessionId={}", sessionId, e);
                return false;
            }
        }
    }

    public void rewindLastTurn() {
        synchronized (lock) {
            try {
                if (!SessionSnapshotReader.hasRecoverableLlmLog(sessionsDir, sessionId)) {
                    pruneTrackingMaps();
                    return;
                }
                var anchor = findLatestEligibleAnchor();
                if (anchor != null) {
                    openOrGetStore().appendTurnRewind(anchor.turnId());
                    reprojectAfterRewind();
                }
            } catch (RuntimeException e) {
                LOGGER.warn("failed to rewind local llm context log, sessionId={}", sessionId, e);
            }
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            if (store != null) {
                store.close();
                store = null;
            }
        }
    }

    private void reconcileOnLoad() {
        synchronized (lock) {
            try {
                var outcome = LlmContextLogReconciler.reconcileOnLoad(
                        sessionsDir, sessionId, agent, transcriptRecorder, this::openOrGetStore);
                if (outcome.reconciled()) seedRestoredMessages(outcome.seeded(), outcome.turnIdByMessageId());
            } catch (RuntimeException e) {
                LOGGER.warn("failed to reconcile local llm context log on load, sessionId={}", sessionId, e);
            }
        }
    }

    private Set<String> collectRemovedTurnIds(List<Message> removedMessages) {
        var turnIds = new LinkedHashSet<String>();
        for (var message : removedMessages) {
            if (message == null || message.contextTrackingId() == null) continue;
            var ref = persistedByTrackingId.get(message.contextTrackingId());
            if (ref != null && ref.turnId() != null) {
                turnIds.add(ref.turnId());
            }
        }
        return turnIds;
    }

    private void reprojectAfterRewind() {
        var snapshot = SessionSnapshotReader.readLlmLog(sessionsDir, sessionId);
        var projected = SessionContextProjector.projectDetailed(
                snapshot.turns(), snapshot.messages(), snapshot.views(),
                snapshot::readBlob, ContextProjectionOptions.forResume());
        LlmContextLogReconciler.applyProjectedToAgent(agent, agent.getMessages(), projected);
        seedRestoredMessages(projected, LlmContextLogReconciler.buildTurnIdByMessageId(snapshot));
    }

    private void commitActiveTurn(String turnId) {
        if (activeTurnWriteFailed) {
            invalidateTurnTracking(turnId);
            markUntrackedMessagesIgnored();
            return;
        }
        flushNewMessages(turnId);
        if (activeTurnFirstSeq == null || activeTurnLastSeq == null) {
            invalidateTurnTracking(turnId);
            markUntrackedMessagesIgnored();
            return;
        }
        var eventSeq = transcriptRecorder != null ? transcriptRecorder.store().maxSeq() : null;
        openOrGetStore().appendTurnCommit(turnId, activeTurnFirstSeq, activeTurnLastSeq, eventSeq, false);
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
        var viewType = activeTurnId == null
                ? SessionContextView.TYPE_MANUAL_COMPACT
                : snapshot.forced() ? SessionContextView.TYPE_FORCE_COMPRESSION : SessionContextView.TYPE_AUTO_COMPRESSION;
        openOrGetStore().appendCompressionView(anchor.turnId(), anchor.afterLlmSeq(), viewType, effectiveSynthetic, keptIds);
    }

    private void flushNewMessages(String turnId) {
        var live = agent.getMessages();
        if (live == null || live.isEmpty()) return;
        for (var message : live) {
            if (message == null || message.role == RoleType.SYSTEM) continue;
            var trackingId = message.ensureContextTrackingId();
            if (isTracked(trackingId)) continue;
            var appended = openOrGetStore().appendMessage(turnId, message, false);
            persistedByTrackingId.put(trackingId, new PersistedRef(appended.id(), appended.seq(), turnId));
            if (activeTurnFirstSeq == null) activeTurnFirstSeq = appended.seq();
            activeTurnLastSeq = appended.seq();
        }
    }

    private boolean isTracked(String trackingId) {
        return persistedByTrackingId.containsKey(trackingId)
                || syntheticTrackingIds.contains(trackingId)
                || ignoredTrackingIds.contains(trackingId);
    }

    private void ensureLegacyBaselineIfNeeded() {
        if (baselineChecked) return;
        if (SessionSnapshotReader.hasRecoverableLlmLog(sessionsDir, sessionId)) {
            baselineChecked = true;
            return;
        }
        var existing = LlmContextLogReconciler.extractNonSystem(agent.getMessages());
        if (existing.isEmpty()) {
            baselineChecked = true;
            return;
        }
        var targetStore = openOrGetStore();
        for (var group : LlmContextLogReconciler.splitIntoTurns(existing)) {
            var baselineTurnId = UUID.randomUUID().toString();
            Long firstSeq = null;
            Long lastSeq = null;
            for (var message : group) {
                var trackingId = message.ensureContextTrackingId();
                var appended = targetStore.appendMessage(baselineTurnId, message, false);
                persistedByTrackingId.put(trackingId, new PersistedRef(appended.id(), appended.seq(), baselineTurnId));
                if (firstSeq == null) firstSeq = appended.seq();
                lastSeq = appended.seq();
            }
            if (firstSeq != null && lastSeq != null) {
                targetStore.appendTurnCommit(baselineTurnId, firstSeq, lastSeq, null, true);
            }
        }
        baselineChecked = true;
    }

    private ViewAnchor resolveViewAnchor() {
        if (activeTurnId != null && activeTurnLastSeq != null) {
            return new ViewAnchor(activeTurnId, activeTurnLastSeq);
        }
        return findLatestEligibleAnchor();
    }

    private ViewAnchor findLatestEligibleAnchor() {
        var snapshot = SessionSnapshotReader.readLlmLog(sessionsDir, sessionId);
        var turns = snapshot.turns();
        for (int i = turns.size() - 1; i >= 0; i--) {
            var turn = turns.get(i);
            if (turn.isEligibleForProjection()) {
                return new ViewAnchor(turn.turnId(), turn.lastLlmSeq());
            }
        }
        return null;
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

    private void clearActiveTurn() {
        activeTurnId = null;
        activeTurnFirstSeq = null;
        activeTurnLastSeq = null;
        activeTurnWriteFailed = false;
    }

    private LlmContextLogStore openOrGetStore() {
        if (store == null) store = LlmContextLogStore.open(sessionsDir, sessionId);
        return store;
    }

    private record PersistedRef(String messageId, long seq, String turnId) { }

    private record ViewAnchor(String turnId, long afterLlmSeq) { }
}
