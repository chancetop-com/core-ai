package ai.core.session.transcript;

import ai.core.agent.AgentPersistence;
import ai.core.agent.NodeStatus;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.FileSessionPersistence;
import ai.core.session.SessionFileNames;
import ai.core.session.SessionLoad;
import ai.core.session.SessionLoads;
import ai.core.session.context.ContextProjectionOptions;
import ai.core.session.context.MessageSerializer;
import ai.core.session.context.SessionContextMessage;
import ai.core.session.context.SessionContextProjector;
import ai.core.session.context.SessionContextTurn;
import ai.core.session.context.SessionContextView;
import core.framework.json.JSON;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Forks a local CLI/Desktop session using strictly read-only snapshot reads on the source session,
 * producing an independent child session with copied blobs, inherited transcript markers, and a
 * materialized {@code .data} cache.
 *
 * @author xander
 */
public final class LocalSessionForker {
    private static final Logger LOGGER = LoggerFactory.getLogger(LocalSessionForker.class);

    public static ForkResult fork(Path sessionsDir, String sourceSessionId, String targetSessionId) {
        return fork(sessionsDir, sourceSessionId, targetSessionId, null);
    }

    public static ForkResult fork(Path sessionsDir, String sourceSessionId, String targetSessionId, Long upToTurnSeq) {
        validateIds(sessionsDir, sourceSessionId, targetSessionId);
        try {
            if (SessionSnapshotReader.hasRecoverableLlmLog(sessionsDir, sourceSessionId)) {
                return forkFromLlmLog(sessionsDir, sourceSessionId, targetSessionId, upToTurnSeq);
            }
            return forkFromLegacyData(sessionsDir, sourceSessionId, targetSessionId, upToTurnSeq);
        } catch (RuntimeException | Error e) {
            cleanupTarget(sessionsDir, targetSessionId);
            throw e;
        }
    }

    private static void validateIds(Path sessionsDir, String sourceSessionId, String targetSessionId) {
        SessionFileNames.check(sourceSessionId);
        SessionFileNames.check(targetSessionId);
        FileSessionPersistence.rejectSubagentId(sourceSessionId);
        FileSessionPersistence.rejectSubagentId(targetSessionId);
        if (sourceSessionId.equals(targetSessionId)) {
            throw new IllegalArgumentException("target session id must differ from source session id");
        }
        if (Files.exists(sessionsDir.resolve(targetSessionId + ".data"))
                || LlmContextLogStore.exists(sessionsDir, targetSessionId)) {
            throw new IllegalArgumentException("target session already exists: " + targetSessionId);
        }
    }

    private static ForkResult forkFromLlmLog(Path sessionsDir, String sourceSessionId,
                                             String targetSessionId, Long upToTurnSeq) {
        var snapshot = SessionSnapshotReader.readLlmLog(sessionsDir, sourceSessionId);
        var eligibleTurns = snapshot.turns().stream()
                .filter(SessionContextTurn::isEligibleForProjection)
                .sorted(Comparator.comparingLong(SessionContextTurn::turnSeq))
                .toList();
        if (eligibleTurns.isEmpty()) {
            throw new IllegalArgumentException("source session has no completed turns to fork: " + sourceSessionId);
        }
        var anchorTurn = resolveAnchorTurn(eligibleTurns, upToTurnSeq);
        var cutoffEventSeq = resolveCutoffEventSeq(snapshot, eligibleTurns, anchorTurn);
        var copiedEventSeqs = copyInheritedTranscript(sessionsDir, sourceSessionId, targetSessionId, cutoffEventSeq, null);

        cloneLlmLogEntries(sessionsDir, targetSessionId, snapshot, eligibleTurns, anchorTurn, copiedEventSeqs);
        var childSnapshot = SessionSnapshotReader.readLlmLog(sessionsDir, targetSessionId);
        var projected = SessionContextProjector.project(
                childSnapshot.turns(), childSnapshot.messages(), childSnapshot.views(),
                childSnapshot::readBlob, ContextProjectionOptions.forResume());
        var fullHistory = buildFullDisplayHistory(childSnapshot);
        saveDataCache(sessionsDir, targetSessionId, projected, fullHistory);
        return new ForkResult(targetSessionId, sourceSessionId, anchorTurn.turnSeq(), projected.size());
    }

    private static ForkResult forkFromLegacyData(Path sessionsDir, String sourceSessionId,
                                                 String targetSessionId, Long upToTurnSeq) {
        var persistence = new FileSessionPersistence(sessionsDir.toString());
        var load = SessionLoads.load(persistence, sourceSessionId);
        if (!(load instanceof SessionLoad.Ok ok)) {
            throw new IllegalArgumentException("source session is not readable: " + sourceSessionId);
        }
        var nonSystem = LlmContextLogReconciler.extractNonSystem(ok.domain().messages);
        var groups = LlmContextLogReconciler.splitIntoTurns(nonSystem);
        if (groups.isEmpty()) {
            throw new IllegalArgumentException("source session has no messages to fork: " + sourceSessionId);
        }
        int takeTurns = groups.size();
        if (upToTurnSeq != null) {
            if (upToTurnSeq < 1 || upToTurnSeq > groups.size()) {
                throw new IllegalArgumentException("upToTurnSeq out of range: " + upToTurnSeq);
            }
            takeTurns = upToTurnSeq.intValue();
        }
        var selectedGroups = groups.subList(0, takeTurns);
        var copiedEventSeqs = copyInheritedTranscript(sessionsDir, sourceSessionId, targetSessionId, null, takeTurns);
        var copiedEventMaxSeq = copiedEventSeqs.isEmpty() ? null : copiedEventSeqs.lastKey();
        var selectedMessages = new ArrayList<Message>();
        try (var targetStore = LlmContextLogStore.open(sessionsDir, targetSessionId)) {
            for (int i = 0; i < selectedGroups.size(); i++) {
                var group = selectedGroups.get(i);
                var turnId = UUID.randomUUID().toString();
                Long firstSeq = null;
                Long lastSeq = null;
                for (var message : group) {
                    var appended = targetStore.appendMessage(turnId, message, true);
                    if (firstSeq == null) firstSeq = appended.seq();
                    lastSeq = appended.seq();
                    selectedMessages.add(message);
                }
                if (firstSeq != null && lastSeq != null) {
                    var eventSeq = i == selectedGroups.size() - 1 ? copiedEventMaxSeq : null;
                    targetStore.appendTurnCommit(turnId, firstSeq, lastSeq, eventSeq, true);
                }
            }
        }
        var history = buildDisplayHistoryFromMessages(selectedMessages);
        saveDataCache(sessionsDir, targetSessionId, selectedMessages, history);
        return new ForkResult(targetSessionId, sourceSessionId, takeTurns, selectedMessages.size());
    }

    private static SessionContextTurn resolveAnchorTurn(List<SessionContextTurn> eligibleTurns, Long upToTurnSeq) {
        if (upToTurnSeq == null) return eligibleTurns.getLast();
        for (var turn : eligibleTurns) {
            if (turn.turnSeq() == upToTurnSeq) return turn;
        }
        throw new IllegalArgumentException("completed turn not found: " + upToTurnSeq);
    }

    private static Long resolveCutoffEventSeq(SessionSnapshotReader.LlmLogSnapshot snapshot,
                                              List<SessionContextTurn> eligibleTurns,
                                              SessionContextTurn anchorTurn) {
        for (int i = eligibleTurns.size() - 1; i >= 0; i--) {
            var turn = eligibleTurns.get(i);
            if (turn.turnSeq() > anchorTurn.turnSeq()) continue;
            var eventSeq = snapshot.eventSeqOfTurn(turn.turnId());
            if (eventSeq != null) return eventSeq;
        }
        return null;
    }

    private static void cloneLlmLogEntries(Path sessionsDir, String targetSessionId,
                                           SessionSnapshotReader.LlmLogSnapshot snapshot,
                                           List<SessionContextTurn> eligibleTurns,
                                           SessionContextTurn anchorTurn, NavigableMap<Long, Long> copiedEventSeqs) {
        var selectedTurns = eligibleTurns.stream()
                .filter(t -> t.turnSeq() <= anchorTurn.turnSeq())
                .toList();
        var messagesByTurn = groupMessagesByTurn(snapshot.messages(), anchorTurn.lastLlmSeq());
        var oldToNewTurnId = HashMap.<String, String>newHashMap(selectedTurns.size());
        var oldToNewMsgId = HashMap.<String, String>newHashMap(snapshot.messages().size());
        var oldSeqToNewSeq = new TreeMap<Long, Long>();
        var copiedMaxEventSeq = copiedEventSeqs.isEmpty() ? null : copiedEventSeqs.lastKey();

        try (var targetStore = LlmContextLogStore.open(sessionsDir, targetSessionId)) {
            for (int i = 0; i < selectedTurns.size(); i++) {
                var srcTurn = selectedTurns.get(i);
                var turnMsgs = messagesByTurn.getOrDefault(srcTurn.turnId(), List.of());
                var newTurnId = UUID.randomUUID().toString();
                Long firstSeq = null;
                Long lastSeq = null;
                for (var srcMsg : turnMsgs) {
                    if (srcMsg.role() == RoleType.SYSTEM) continue;
                    var materialized = materializeMessage(srcMsg, snapshot);
                    if (materialized == null) continue;
                    var appended = targetStore.appendMessage(newTurnId, materialized, true);
                    oldToNewMsgId.put(srcMsg.id(), appended.id());
                    oldSeqToNewSeq.put(srcMsg.seq(), appended.seq());
                    if (firstSeq == null) firstSeq = appended.seq();
                    lastSeq = appended.seq();
                }
                if (firstSeq == null || lastSeq == null) continue;
                var srcEventSeq = snapshot.eventSeqOfTurn(srcTurn.turnId());
                var eventSeq = resolveClonedEventSeq(srcEventSeq, copiedEventSeqs,
                        i == selectedTurns.size() - 1 ? copiedMaxEventSeq : null);
                targetStore.appendTurnCommit(newTurnId, firstSeq, lastSeq, eventSeq, srcTurn.legacyBaseline());
                oldToNewTurnId.put(srcTurn.turnId(), newTurnId);
            }
            cloneActiveViews(targetStore, snapshot, anchorTurn, oldToNewTurnId, oldToNewMsgId, oldSeqToNewSeq);
        }
    }

    private static Long resolveClonedEventSeq(Long srcEventSeq, NavigableMap<Long, Long> copiedEventSeqs, Long fallback) {
        if (srcEventSeq != null && !copiedEventSeqs.isEmpty()) {
            var floor = copiedEventSeqs.floorEntry(srcEventSeq);
            if (floor != null) return floor.getValue();
        }
        return fallback;
    }

    private static void cloneActiveViews(LlmContextLogStore targetStore, SessionSnapshotReader.LlmLogSnapshot snapshot,
                                         SessionContextTurn anchorTurn, Map<String, String> oldToNewTurnId,
                                         Map<String, String> oldToNewMsgId, NavigableMap<Long, Long> oldSeqToNewSeq) {
        var views = snapshot.views().stream()
                .filter(v -> v != null && !v.invalidatedByRewind() && v.afterLlmSeq() <= anchorTurn.lastLlmSeq())
                .sorted(Comparator.comparingLong(SessionContextView::viewSeq))
                .toList();
        for (var view : views) {
            var newTurnId = oldToNewTurnId.get(view.afterTurnId());
            var mappedAfter = oldSeqToNewSeq.floorEntry(view.afterLlmSeq());
            if (newTurnId == null || mappedAfter == null) continue;
            var synthetic = MessageSerializer.fromJsonList(view.syntheticMessagesJson()).stream()
                    .filter(m -> m != null && m.role != RoleType.SYSTEM)
                    .toList();
            var keptIds = new ArrayList<String>();
            for (var oldId : MessageSerializer.fromStringListJson(view.keptMessageIdsJson())) {
                var mapped = oldToNewMsgId.get(oldId);
                if (mapped != null) keptIds.add(mapped);
            }
            targetStore.appendCompressionView(newTurnId, mappedAfter.getValue(), view.viewType(), synthetic, keptIds);
        }
    }

    private static NavigableMap<Long, Long> copyInheritedTranscript(Path sessionsDir, String sourceSessionId,
                                                                    String targetSessionId, Long cutoffEventSeq,
                                                                    Integer maxCompletedTurns) {
        var copiedMap = new TreeMap<Long, Long>();
        var sourceRecords = SessionSnapshotReader.readTranscriptRecords(sessionsDir, sourceSessionId);
        if (sourceRecords.isEmpty()) return copiedMap;
        var effectiveCutoff = cutoffEventSeq != null ? cutoffEventSeq
                : resolveCutoffByTurnCount(sourceRecords, maxCompletedTurns);
        var filtered = new ArrayList<TranscriptRecord>();
        var copiedSeqs = new HashSet<Long>();
        for (var record : sourceRecords) {
            if (effectiveCutoff != null && record.seq > effectiveCutoff) continue;
            var copy = TranscriptRecord.fromMap(record.toMap());
            if (copy.turnId != null) copy.put("inherited", Boolean.TRUE);
            filtered.add(copy);
            copiedSeqs.add(copy.seq);
            copiedMap.put(copy.seq, copy.seq);
        }
        if (filtered.isEmpty()) return copiedMap;
        copyTranscriptBlobs(sessionsDir, sourceSessionId, targetSessionId, copiedSeqs);
        try (var targetStore = TranscriptStore.open(sessionsDir, targetSessionId)) {
            for (var record : filtered) {
                targetStore.append(record);
            }
        }
        return copiedMap;
    }

    private static Long resolveCutoffByTurnCount(List<TranscriptRecord> records, Integer maxCompletedTurns) {
        if (maxCompletedTurns == null) return null;
        int completed = 0;
        for (var record : records) {
            if (TranscriptKinds.TURN_COMPLETE.equals(record.kind) && !Boolean.TRUE.equals(record.bool("cancelled"))) {
                completed++;
                if (completed >= maxCompletedTurns) return record.seq;
            }
        }
        return null;
    }

    private static void copyTranscriptBlobs(Path sessionsDir, String sourceSessionId,
                                            String targetSessionId, Set<Long> copiedSeqs) {
        var sourceBlobs = sessionsDir.resolve(sourceSessionId + ".blobs");
        if (!Files.isDirectory(sourceBlobs)) return;
        var targetBlobs = sessionsDir.resolve(targetSessionId + ".blobs");
        try (var stream = Files.list(sourceBlobs)) {
            for (var entry : stream.toList()) {
                var fileName = entry.getFileName();
                if (fileName == null) continue;
                var name = fileName.toString();
                if (name.startsWith(LlmContextLogStore.BLOB_PREFIX)) continue;
                if (!matchesCopiedSeq(name, copiedSeqs)) continue;
                Files.createDirectories(targetBlobs);
                Files.copy(entry, targetBlobs.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("failed to copy transcript blobs for fork: " + targetSessionId, e);
        }
    }

    private static boolean matchesCopiedSeq(String name, Set<Long> copiedSeqs) {
        int dot = name.indexOf('.');
        if (dot <= 0) return false;
        try {
            return copiedSeqs.contains(Long.valueOf(name.substring(0, dot)));
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static Map<String, List<SessionContextMessage>> groupMessagesByTurn(List<SessionContextMessage> messages,
                                                                                long maxLlmSeq) {
        var map = new HashMap<String, List<SessionContextMessage>>();
        messages.stream()
                .filter(m -> m != null && m.turnId() != null && m.seq() <= maxLlmSeq)
                .sorted(Comparator.comparingLong(SessionContextMessage::seq))
                .forEach(m -> map.computeIfAbsent(m.turnId(), k -> new ArrayList<>()).add(m));
        return map;
    }

    private static Message materializeMessage(SessionContextMessage entry, SessionSnapshotReader.LlmLogSnapshot snapshot) {
        var message = MessageSerializer.fromJson(entry.payloadJson());
        if (message == null) return null;
        if (entry.blobRef() != null && !entry.blobRef().isBlank()) {
            var resolved = snapshot.readBlob(entry.blobRef());
            if (resolved == null) {
                throw new IllegalStateException("failed to read externalized local payload blob: " + entry.blobRef());
            }
            message.content = new ArrayList<>(MessageSerializer.decodeExternalizedContent(resolved));
        }
        return message;
    }

    private static List<Message> buildFullDisplayHistory(SessionSnapshotReader.LlmLogSnapshot snapshot) {
        var eligibleTurnIds = new HashSet<String>();
        for (var turn : snapshot.turns()) {
            if (turn.isEligibleForProjection()) eligibleTurnIds.add(turn.turnId());
        }
        var ordered = snapshot.messages().stream()
                .filter(m -> m != null && eligibleTurnIds.contains(m.turnId())
                        && (m.role() == RoleType.USER || m.role() == RoleType.ASSISTANT))
                .sorted(Comparator.comparingLong(SessionContextMessage::seq))
                .toList();
        var history = new ArrayList<Message>(ordered.size());
        for (var entry : ordered) {
            var message = materializeMessage(entry, snapshot);
            if (message == null) continue;
            var text = message.getTextContent();
            if (text != null && !text.isBlank()) {
                history.add(Message.of(message.role, text));
            }
        }
        return history;
    }

    private static List<Message> buildDisplayHistoryFromMessages(List<Message> messages) {
        var history = new ArrayList<Message>(messages.size());
        for (var msg : messages) {
            if (msg == null || msg.role != RoleType.USER && msg.role != RoleType.ASSISTANT) continue;
            var text = msg.getTextContent();
            if (text != null && !text.isBlank()) history.add(Message.of(msg.role, text));
        }
        return history;
    }

    private static void saveDataCache(Path sessionsDir, String targetSessionId,
                                      List<Message> messages, List<Message> history) {
        var persistence = new FileSessionPersistence(sessionsDir.toString());
        var domain = AgentPersistence.AgentPersistenceDomain.of(
                messages, history.isEmpty() ? null : history, NodeStatus.COMPLETED);
        persistence.save(targetSessionId, JSON.toJSON(domain));
    }

    private static void cleanupTarget(Path sessionsDir, String targetSessionId) {
        try {
            Files.deleteIfExists(sessionsDir.resolve(targetSessionId + ".data"));
        } catch (IOException e) {
            LOGGER.debug("failed to clean up forked .data file, sessionId={}", targetSessionId, e);
        }
        LlmContextLogStore.delete(sessionsDir, targetSessionId);
        TranscriptStore.delete(sessionsDir, targetSessionId);
    }

    private LocalSessionForker() {
    }

    public record ForkResult(String sessionId, String forkedFromSessionId, long forkedTurnSeq, int messageCount) { }
}
