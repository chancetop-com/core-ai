package ai.core.session.transcript;

import ai.core.agent.Agent;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.context.ContextProjectionOptions;
import ai.core.session.context.MessageSerializer;
import ai.core.session.context.SessionContextMessage;
import ai.core.session.context.SessionContextProjector;
import ai.core.session.context.SessionContextTurn;
import ai.core.session.context.SessionContextView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Reconciles persisted {@code .data} working windows against {@code .llm.jsonl} on startup and
 * splits pre-existing legacy conversations into individually rewindable turns.
 *
 * @author xander
 */
final class LlmContextLogReconciler {
    private static final Logger LOGGER = LoggerFactory.getLogger(LlmContextLogReconciler.class);

    static List<List<Message>> splitIntoTurns(List<Message> nonSystemMessages) {
        if (nonSystemMessages == null || nonSystemMessages.isEmpty()) return List.of();
        var turns = new ArrayList<List<Message>>();
        var current = new ArrayList<Message>();
        for (var message : nonSystemMessages) {
            if (message.role == RoleType.USER && !current.isEmpty()) {
                turns.add(List.copyOf(current));
                current.clear();
            }
            current.add(message);
        }
        if (!current.isEmpty()) {
            turns.add(List.copyOf(current));
        }
        return turns;
    }

    static List<Message> extractNonSystem(List<Message> messages) {
        if (messages == null || messages.isEmpty()) return List.of();
        var result = new ArrayList<Message>(messages.size());
        for (var message : messages) {
            if (message != null && message.role != RoleType.SYSTEM) {
                result.add(message);
            }
        }
        return result;
    }

    static Message leadingSystem(List<Message> messages) {
        if (messages == null || messages.isEmpty()) return null;
        var first = messages.getFirst();
        return first != null && first.role == RoleType.SYSTEM ? first : null;
    }

    static boolean isDataAheadOfLlmLog(List<Message> liveNonSystem,
                                       List<SessionContextProjector.ProjectedMessage> projected,
                                       SessionSnapshotReader.LlmLogSnapshot snapshot,
                                       TranscriptRecorder transcriptRecorder) {
        if (liveNonSystem.isEmpty()) return false;
        var latestEventSeq = transcriptRecorder != null && !transcriptRecorder.tookOver() ? transcriptRecorder.latestCompletedEventSeq() : null;
        if (latestEventSeq != null && snapshot.lastCommittedEventSeq() != null) {
            return latestEventSeq > snapshot.lastCommittedEventSeq();
        }
        if (liveNonSystem.size() <= projected.size() || !startsWithMessages(liveNonSystem, projected)) {
            return false;
        }
        var trailing = liveNonSystem.subList(projected.size(), liveNonSystem.size());
        return !matchesRewoundTurn(trailing, snapshot);
    }

    static ReconcileOutcome reconcileOnLoad(Path sessionsDir, String sessionId, Agent agent,
                                            TranscriptRecorder transcriptRecorder,
                                            Supplier<LlmContextLogStore> storeSupplier) {
        if (!SessionSnapshotReader.hasRecoverableLlmLog(sessionsDir, sessionId)) {
            return ReconcileOutcome.empty();
        }
        var snapshot = SessionSnapshotReader.readLlmLog(sessionsDir, sessionId);
        var projected = SessionContextProjector.projectDetailed(
                snapshot.turns(), snapshot.messages(), snapshot.views(),
                snapshot::readBlob, ContextProjectionOptions.forResume());
        var live = agent.getMessages();
        var liveNonSystem = extractNonSystem(live);
        if (isDataAheadOfLlmLog(liveNonSystem, projected, snapshot, transcriptRecorder)) {
            return catchUpFromLiveData(liveNonSystem, projected, snapshot, transcriptRecorder, storeSupplier);
        }
        applyProjectedToAgent(agent, live, projected);
        if (transcriptRecorder != null && (snapshot.lastCommittedEventSeq() == null || transcriptRecorder.tookOver())) {
            Long eventSeq = transcriptRecorder.coveredEventSeq();
            if (eventSeq == null) eventSeq = transcriptRecorder.store().maxSeq();
            vouchForTranscript(snapshot, eventSeq, storeSupplier);
        }
        var turnIdByMsgId = buildTurnIdByMessageId(snapshot);
        return new ReconcileOutcome(true, projected, turnIdByMsgId);
    }

    static void applyProjectedToAgent(Agent agent, List<Message> currentLive,
                                      List<SessionContextProjector.ProjectedMessage> projected) {
        var system = leadingSystem(currentLive);
        var restored = new ArrayList<Message>(projected.size() + (system != null ? 1 : 0));
        if (system != null) restored.add(system);
        for (var item : projected) {
            restored.add(item.message());
        }
        var existingHistory = agent.getHistory();
        var preservedHistory = existingHistory != null && !existingHistory.isEmpty() ? List.copyOf(existingHistory) : null;
        agent.restorePersistedState(restored, preservedHistory);
    }

    static Map<String, String> buildTurnIdByMessageId(SessionSnapshotReader.LlmLogSnapshot snapshot) {
        var map = HashMap.<String, String>newHashMap(snapshot.messages().size());
        for (var msg : snapshot.messages()) {
            if (msg.id() != null && msg.turnId() != null) {
                map.put(msg.id(), msg.turnId());
            }
        }
        return map;
    }

    private static ReconcileOutcome catchUpFromLiveData(List<Message> liveNonSystem,
                                                        List<SessionContextProjector.ProjectedMessage> projected,
                                                        SessionSnapshotReader.LlmLogSnapshot snapshot,
                                                        TranscriptRecorder transcriptRecorder,
                                                        Supplier<LlmContextLogStore> storeSupplier) {
        var turnIdByMsgId = buildTurnIdByMessageId(snapshot);
        var eventSeq = transcriptRecorder != null ? transcriptRecorder.coveredEventSeq() : null;
        if (startsWithMessages(liveNonSystem, projected)) {
            if (liveNonSystem.size() == projected.size()) vouchForTranscript(snapshot, eventSeq, storeSupplier);
            return catchUpTrailingTurns(liveNonSystem, projected, eventSeq, storeSupplier, turnIdByMsgId);
        }
        return catchUpDivergedWindow(liveNonSystem, eventSeq, storeSupplier, turnIdByMsgId);
    }

    private static ReconcileOutcome catchUpTrailingTurns(List<Message> liveNonSystem,
                                                         List<SessionContextProjector.ProjectedMessage> projected,
                                                         Long eventSeq,
                                                         Supplier<LlmContextLogStore> storeSupplier,
                                                         Map<String, String> turnIdByMsgId) {
        var matched = new ArrayList<SessionContextProjector.ProjectedMessage>(liveNonSystem.size());
        int prefixCount = matchPrefix(liveNonSystem, projected, matched);
        var trailing = liveNonSystem.subList(prefixCount, liveNonSystem.size());
        if (!trailing.isEmpty()) {
            appendTurns(trailing, eventSeq, storeSupplier.get(), matched, turnIdByMsgId, eventSeq == null);
        }
        return new ReconcileOutcome(true, matched, turnIdByMsgId);
    }

    private static ReconcileOutcome catchUpDivergedWindow(List<Message> liveNonSystem,
                                                          Long eventSeq,
                                                          Supplier<LlmContextLogStore> storeSupplier,
                                                          Map<String, String> turnIdByMsgId) {
        var matched = new ArrayList<SessionContextProjector.ProjectedMessage>(liveNonSystem.size());
        var store = storeSupplier.get();
        var lastAnchor = appendTurns(liveNonSystem, eventSeq, store, matched, turnIdByMsgId, eventSeq == null);
        if (lastAnchor != null) {
            var keptIds = matched.stream().map(SessionContextProjector.ProjectedMessage::sourceMessageId).toList();
            store.appendCompressionView(lastAnchor.turnId(), lastAnchor.lastSeq(),
                    SessionContextView.TYPE_AUTO_COMPRESSION, List.of(), keptIds);
        }
        return new ReconcileOutcome(true, matched, turnIdByMsgId);
    }

    /**
     * In a conversation that was taken over only the last turn answers for the transcript. When an undo takes back that
     * one, the turn before it has to, or a later start would compare the number of messages and cut or repeat turns.
     */
    static void vouchAfterUndo(Path sessionsDir, String sessionId, long eventSeq, Supplier<LlmContextLogStore> storeSupplier) {
        try {
            var snapshot = SessionSnapshotReader.readLlmLog(sessionsDir, sessionId);
            if (snapshot.lastCommittedEventSeq() == null) vouchForTranscript(snapshot, eventSeq, storeSupplier);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to confirm the transcript after an undo, sessionId={}", sessionId, e);
        }
    }

    /** The transcript was just brought in line with this log; from now on the log answers for it up to here. */
    private static void vouchForTranscript(SessionSnapshotReader.LlmLogSnapshot snapshot, Long eventSeq,
                                           Supplier<LlmContextLogStore> storeSupplier) {
        var last = snapshot.turns().stream().filter(SessionContextTurn::isEligibleForProjection)
                .reduce((first, second) -> second).orElse(null);
        if (last == null || eventSeq == null) return;
        storeSupplier.get().appendTurnCommit(last.turnId(), last.firstLlmSeq(), last.lastLlmSeq(), eventSeq, last.legacyBaseline());
    }

    /** Writes a conversation that predates the log, one committed turn per user message. */
    static List<SessionContextProjector.ProjectedMessage> appendBaseline(List<Message> messages, Long eventSeq,
                                                                         LlmContextLogStore store,
                                                                         Map<String, String> turnIdByMsgId) {
        var written = new ArrayList<SessionContextProjector.ProjectedMessage>(messages.size());
        appendTurns(messages, eventSeq, store, written, turnIdByMsgId, true);
        return written;
    }

    /** Copies from a snapshot that no transcript confirms are marked as legacy: they are not work the transcript missed. */
    private static TurnAnchor appendTurns(List<Message> messages, Long eventSeq, LlmContextLogStore store,
                                          List<SessionContextProjector.ProjectedMessage> outMatched,
                                          Map<String, String> turnIdByMsgId, boolean legacyBaseline) {
        var turns = splitIntoTurns(messages);
        TurnAnchor lastAnchor = null;
        for (int i = 0; i < turns.size(); i++) {
            var turnId = UUID.randomUUID().toString();
            Long firstSeq = null;
            Long lastSeq = null;
            for (var message : turns.get(i)) {
                var appended = store.appendMessage(turnId, message, false);
                outMatched.add(new SessionContextProjector.ProjectedMessage(message, appended.id(), appended.seq()));
                turnIdByMsgId.put(appended.id(), turnId);
                if (firstSeq == null) firstSeq = appended.seq();
                lastSeq = appended.seq();
            }
            if (firstSeq != null && lastSeq != null) {
                var commitEventSeq = i == turns.size() - 1 ? eventSeq : null;
                store.appendTurnCommit(turnId, firstSeq, lastSeq, commitEventSeq, legacyBaseline);
                lastAnchor = new TurnAnchor(turnId, lastSeq);
            }
        }
        return lastAnchor;
    }

    private static boolean matchesRewoundTurn(List<Message> trailing, SessionSnapshotReader.LlmLogSnapshot snapshot) {
        var rewoundTurnIds = new HashSet<String>();
        for (var turn : snapshot.turns()) {
            if (turn.rewound()) rewoundTurnIds.add(turn.turnId());
        }
        if (rewoundTurnIds.isEmpty()) return false;
        var rewoundMessages = new ArrayList<Message>();
        var ordered = snapshot.messages().stream()
                .filter(m -> m != null && rewoundTurnIds.contains(m.turnId()))
                .sorted(Comparator.comparingLong(SessionContextMessage::seq))
                .toList();
        for (var entry : ordered) {
            var message = materializeEntry(entry, snapshot);
            if (message != null) rewoundMessages.add(message);
        }
        if (rewoundMessages.size() < trailing.size()) return false;
        int offset = rewoundMessages.size() - trailing.size();
        for (int i = 0; i < trailing.size(); i++) {
            if (!sameMessageContent(trailing.get(i), rewoundMessages.get(offset + i))) return false;
        }
        return true;
    }

    private static Message materializeEntry(SessionContextMessage entry, SessionSnapshotReader.LlmLogSnapshot snapshot) {
        var message = MessageSerializer.fromJson(entry.payloadJson());
        if (message == null) return null;
        if (entry.blobRef() != null && !entry.blobRef().isBlank()) {
            var resolved = snapshot.readBlob(entry.blobRef());
            if (resolved != null) {
                message.content = new ArrayList<>(MessageSerializer.decodeExternalizedContent(resolved));
            }
        }
        return message;
    }

    private static int matchPrefix(List<Message> liveNonSystem,
                                   List<SessionContextProjector.ProjectedMessage> projected,
                                   List<SessionContextProjector.ProjectedMessage> outMatched) {
        int count = 0;
        while (count < liveNonSystem.size() && count < projected.size()) {
            var liveMsg = liveNonSystem.get(count);
            var proj = projected.get(count);
            if (!sameMessageContent(liveMsg, proj.message())) break;
            outMatched.add(new SessionContextProjector.ProjectedMessage(liveMsg, proj.sourceMessageId(), proj.sourceSeq()));
            count++;
        }
        return count;
    }

    private static boolean startsWithMessages(List<Message> live,
                                              List<SessionContextProjector.ProjectedMessage> projected) {
        if (projected.isEmpty() || live.size() < projected.size()) return false;
        for (int i = 0; i < projected.size(); i++) {
            if (!sameMessageContent(live.get(i), projected.get(i).message())) return false;
        }
        return true;
    }

    /** Names do not count: the provider clears them on the live message, after a checkpoint may have logged it. */
    private static boolean sameMessageContent(Message left, Message right) {
        if (left == null || right == null || left.role != right.role) return false;
        return Objects.equals(left.getJoinedTextContent(), right.getJoinedTextContent())
                && Objects.equals(left.toolCallId, right.toolCallId);
    }

    private LlmContextLogReconciler() {
    }

    record ReconcileOutcome(boolean reconciled,
                            List<SessionContextProjector.ProjectedMessage> seeded,
                            Map<String, String> turnIdByMessageId) {
        static ReconcileOutcome empty() {
            return new ReconcileOutcome(false, List.of(), Map.of());
        }
    }

    private record TurnAnchor(String turnId, long lastSeq) { }
}
