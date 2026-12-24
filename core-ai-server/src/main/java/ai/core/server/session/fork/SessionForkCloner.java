package ai.core.server.session.fork;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.SessionAttachmentRef;
import ai.core.server.session.context.SessionContextPayloadStore;
import ai.core.server.session.context.SessionContextViewRecord;
import ai.core.server.session.context.SessionLlmMessageRecord;
import ai.core.server.session.context.SessionTurnRecord;
import ai.core.session.context.MessageSerializer;
import ai.core.session.context.SessionContextTurn;
import ai.core.session.context.ToolHistoryFolder;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Clones immutable context records and display messages for a forked session, preserving exact
 * mid-turn compression view boundaries, rewriting full media/video references, folding tools on
 * agent switch/detach, and rewriting display JSONB identity.
 *
 * @author xander
 */
public final class SessionForkCloner {
    static ClonedContext cloneStructured(CloneContextInput input) {
        var copiedPayloadRefs = new ArrayList<String>();
        try {
            return input.foldTools()
                    ? cloneStructuredFolded(input, copiedPayloadRefs)
                    : cloneStructuredDirect(input, copiedPayloadRefs);
        } catch (RuntimeException e) {
            cleanupPayloads(input.payloadStore(), copiedPayloadRefs);
            throw e;
        }
    }

    public static ClonedContext cloneFromLegacyDisplay(String childSessionId, List<ChatMessage> displayMessages,
                                                       ZonedDateTime now) {
        return SessionForkDisplayHelper.cloneFromLegacyDisplay(childSessionId, displayMessages, now);
    }

    static List<ChatMessage> rewriteDisplayMessages(String sourceSessionId, String childSessionId,
                                                    List<ChatMessage> sourceMessages, Map<String, String> mediaIdMap) {
        return SessionForkDisplayHelper.rewriteDisplayMessages(sourceSessionId, childSessionId, sourceMessages, mediaIdMap);
    }

    private static ClonedContext cloneStructuredDirect(CloneContextInput input, List<String> copiedPayloadRefs) {
        var eligibleTurns = filterEligibleTurns(input.sourceTurns(), input.anchorTurn().turnSeq);
        var messagesByTurn = groupMessagesByTurn(input.sourceMessages(), input.anchorTurn().lastLlmSeq);
        var clonedTurns = new ArrayList<SessionTurnRecord>(eligibleTurns.size());
        var clonedMessages = new ArrayList<SessionLlmMessageRecord>();
        var oldToNewTurnId = HashMap.<String, String>newHashMap(eligibleTurns.size());
        var oldToNewMsgId = HashMap.<String, String>newHashMap(input.sourceMessages().size());
        var oldSeqToNewSeq = new TreeMap<Long, Long>();
        long nextTurnSeq = 0L;
        long nextLlmSeq = 0L;

        for (var srcTurn : eligibleTurns) {
            var turnMsgs = messagesByTurn.getOrDefault(srcTurn.id, List.of());
            var newTurnId = UUID.randomUUID().toString();
            Long firstSeq = null;
            Long lastSeq = null;
            for (var srcMsg : turnMsgs) {
                if (srcMsg.role == RoleType.SYSTEM) continue;
                nextLlmSeq++;
                var newMsg = copyMessageRecord(srcMsg, input, newTurnId, nextLlmSeq, copiedPayloadRefs);
                clonedMessages.add(newMsg);
                oldToNewMsgId.put(srcMsg.id, newMsg.id);
                oldSeqToNewSeq.put(srcMsg.seq, nextLlmSeq);
                if (firstSeq == null) firstSeq = nextLlmSeq;
                lastSeq = nextLlmSeq;
            }
            if (firstSeq == null) continue;
            nextTurnSeq++;
            clonedTurns.add(copyTurnRecord(srcTurn, input.childSessionId(), newTurnId, nextTurnSeq, firstSeq, lastSeq));
            oldToNewTurnId.put(srcTurn.id, newTurnId);
        }

        var clonedViews = cloneDirectViews(input, oldToNewTurnId, oldToNewMsgId, oldSeqToNewSeq);
        return new ClonedContext(clonedTurns, clonedMessages, clonedViews, copiedPayloadRefs);
    }

    private static ClonedContext cloneStructuredFolded(CloneContextInput input, List<String> copiedPayloadRefs) {
        var eligibleTurns = filterEligibleTurns(input.sourceTurns(), input.anchorTurn().turnSeq);
        var messagesByTurn = groupMessagesByTurn(input.sourceMessages(), input.anchorTurn().lastLlmSeq);
        var sourceById = indexMessagesById(input.sourceMessages());
        var views = eligibleViews(input);
        var splitCutoffsByTurn = splitCutoffsByTurn(views);
        var clonedTurns = new ArrayList<SessionTurnRecord>(eligibleTurns.size());
        var clonedMessages = new ArrayList<SessionLlmMessageRecord>();
        var oldToNewTurnId = HashMap.<String, String>newHashMap(eligibleTurns.size());
        var oldSeqToNewSeq = new TreeMap<Long, Long>();
        var state = new FoldedState(input, clonedMessages, oldSeqToNewSeq, copiedPayloadRefs);
        long nextTurnSeq = 0L;
        long nextLlmSeq = 0L;

        for (var srcTurn : eligibleTurns) {
            var turnRecords = messagesByTurn.getOrDefault(srcTurn.id, List.of());
            var segments = partitionByCutoffs(turnRecords, splitCutoffsByTurn.get(srcTurn.id));
            var newTurnId = UUID.randomUUID().toString();
            var range = appendFoldedSegments(segments, srcTurn.createdAt, newTurnId, nextLlmSeq, state);
            if (range == null) continue;
            nextLlmSeq = range.lastSeq();
            nextTurnSeq++;
            clonedTurns.add(copyTurnRecord(srcTurn, input.childSessionId(), newTurnId, nextTurnSeq,
                    range.firstSeq(), range.lastSeq()));
            oldToNewTurnId.put(srcTurn.id, newTurnId);
        }

        var clonedViews = cloneFoldedViews(input, views, sourceById, oldToNewTurnId, oldSeqToNewSeq);
        return new ClonedContext(clonedTurns, clonedMessages, clonedViews, copiedPayloadRefs);
    }

    private static SeqRange appendFoldedSegments(List<TurnSegment> segments, ZonedDateTime createdAt,
                                                 String newTurnId, long startLlmSeq, FoldedState state) {
        long nextLlmSeq = startLlmSeq;
        Long firstSeq = null;
        Long lastSeq = null;
        for (var segment : segments) {
            var folded = ToolHistoryFolder.fold(materializeTurnMessages(segment.records(), state.input()));
            for (var msg : folded) {
                nextLlmSeq++;
                state.outMessages().add(buildFoldedRecord(
                        msg, state.input(), newTurnId, nextLlmSeq, createdAt, state.copiedPayloadRefs()));
                if (firstSeq == null) firstSeq = nextLlmSeq;
                lastSeq = nextLlmSeq;
            }
            if (lastSeq != null && segment.maxSourceSeq() != null) {
                state.oldSeqToNewSeq().put(segment.maxSourceSeq(), lastSeq);
            }
        }
        return firstSeq == null ? null : new SeqRange(firstSeq, lastSeq);
    }

    private static List<SessionContextViewRecord> cloneDirectViews(CloneContextInput input,
                                                                   Map<String, String> oldToNewTurnId,
                                                                   Map<String, String> oldToNewMsgId,
                                                                   NavigableMap<Long, Long> oldSeqToNewSeq) {
        var result = new ArrayList<SessionContextViewRecord>();
        long nextViewSeq = 0L;
        for (var srcView : eligibleViews(input)) {
            var newTurnId = oldToNewTurnId.get(srcView.afterTurnId);
            var mappedAfter = oldSeqToNewSeq.floorEntry(srcView.afterLlmSeq);
            if (newTurnId == null || mappedAfter == null) continue;
            var synthetic = rewriteMessages(stripSystem(MessageSerializer.fromJsonList(srcView.syntheticMessagesJson)), input);
            var remappedKept = new ArrayList<String>();
            for (var oldId : MessageSerializer.fromStringListJson(srcView.keptMessageIdsJson)) {
                var mapped = oldToNewMsgId.get(oldId);
                if (mapped != null) remappedKept.add(mapped);
            }
            nextViewSeq++;
            result.add(buildViewRecord(new ViewCloneSpec(srcView, input.childSessionId(), nextViewSeq,
                    newTurnId, mappedAfter.getValue(), MessageSerializer.toJsonList(synthetic),
                    MessageSerializer.toStringListJson(remappedKept))));
        }
        return result;
    }

    private static List<SessionContextViewRecord> cloneFoldedViews(CloneContextInput input,
                                                                   List<SessionContextViewRecord> views,
                                                                   Map<String, SessionLlmMessageRecord> sourceById,
                                                                   Map<String, String> oldToNewTurnId,
                                                                   NavigableMap<Long, Long> oldSeqToNewSeq) {
        var result = new ArrayList<SessionContextViewRecord>();
        long nextViewSeq = 0L;
        for (var srcView : views) {
            var newTurnId = oldToNewTurnId.get(srcView.afterTurnId);
            var mappedAfter = oldSeqToNewSeq.floorEntry(srcView.afterLlmSeq);
            if (newTurnId == null || mappedAfter == null) continue;
            var combined = new ArrayList<Message>(
                    rewriteMessages(stripSystem(MessageSerializer.fromJsonList(srcView.syntheticMessagesJson)), input));
            for (var oldId : MessageSerializer.fromStringListJson(srcView.keptMessageIdsJson)) {
                var keptRecord = sourceById.get(oldId);
                if (keptRecord == null || keptRecord.role == RoleType.SYSTEM) continue;
                var msg = materializeMessage(keptRecord, input);
                if (msg != null) combined.add(msg);
            }
            var foldedSynthetic = ToolHistoryFolder.fold(combined);
            nextViewSeq++;
            result.add(buildViewRecord(new ViewCloneSpec(srcView, input.childSessionId(), nextViewSeq,
                    newTurnId, mappedAfter.getValue(), MessageSerializer.toJsonList(foldedSynthetic),
                    MessageSerializer.toStringListJson(List.of()))));
        }
        return result;
    }

    private static SessionLlmMessageRecord copyMessageRecord(SessionLlmMessageRecord srcMsg, CloneContextInput input,
                                                             String newTurnId, long newSeq,
                                                             List<String> copiedPayloadRefs) {
        var record = new SessionLlmMessageRecord();
        record.id = UUID.randomUUID().toString();
        record.sessionId = input.childSessionId();
        record.turnId = newTurnId;
        record.seq = newSeq;
        record.role = srcMsg.role;
        record.schemaVersion = srcMsg.schemaVersion != null
                ? srcMsg.schemaVersion : SessionLlmMessageRecord.CURRENT_SCHEMA_VERSION;
        record.payloadJson = SessionForkMediaHelper.rewriteMessagePayloadJson(
                srcMsg.payloadJson, input.sourceSessionId(), input.childSessionId(),
                input.mediaIdMap(), input.copiedRefs());
        if (srcMsg.blobRef != null && !srcMsg.blobRef.isBlank() && input.payloadStore() != null) {
            copyOrRewriteExternalizedBlob(srcMsg, record, input, newSeq, copiedPayloadRefs);
        }
        record.inherited = Boolean.TRUE;
        record.createdAt = srcMsg.createdAt != null ? srcMsg.createdAt : input.now();
        return record;
    }

    private static void copyOrRewriteExternalizedBlob(SessionLlmMessageRecord srcMsg, SessionLlmMessageRecord target,
                                                      CloneContextInput input, long newSeq,
                                                      List<String> copiedPayloadRefs) {
        if (!input.mediaIdMap().isEmpty() && tryRewriteExternalizedBlob(srcMsg, target, input, newSeq, copiedPayloadRefs)) {
            return;
        }
        target.blobRef = input.payloadStore().copyPayload(
                srcMsg.blobRef, input.childSessionId(), newSeq, copiedPayloadRefs);
    }

    private static boolean tryRewriteExternalizedBlob(SessionLlmMessageRecord srcMsg, SessionLlmMessageRecord target,
                                                      CloneContextInput input, long newSeq,
                                                      List<String> copiedPayloadRefs) {
        var resolved = input.payloadStore().readPayload(srcMsg.blobRef);
        if (resolved == null) {
            throw new IllegalStateException("failed to load externalized message payload: " + srcMsg.blobRef);
        }
        if (!SessionForkMediaHelper.containsRef(resolved, input.mediaIdMap())) return false;
        var msg = MessageSerializer.fromJson(target.payloadJson);
        if (msg == null) return false;
        var rewrittenContent = SessionForkMediaHelper.rewriteText(
                resolved, input.sourceSessionId(), input.childSessionId(), input.mediaIdMap());
        msg.content = new ArrayList<>(MessageSerializer.decodeExternalizedContent(rewrittenContent));
        var externalized = input.payloadStore().externalizeIfNeeded(input.childSessionId(), newSeq, msg);
        target.payloadJson = externalized.payloadJson();
        target.blobRef = externalized.blobRef();
        if (externalized.blobRef() != null) copiedPayloadRefs.add(externalized.blobRef());
        return true;
    }

    private static SessionLlmMessageRecord buildFoldedRecord(Message msg, CloneContextInput input, String newTurnId,
                                                             long newSeq, ZonedDateTime createdAt,
                                                             List<String> copiedPayloadRefs) {
        var record = new SessionLlmMessageRecord();
        record.id = UUID.randomUUID().toString();
        record.sessionId = input.childSessionId();
        record.turnId = newTurnId;
        record.seq = newSeq;
        record.role = msg.role;
        record.schemaVersion = SessionLlmMessageRecord.CURRENT_SCHEMA_VERSION;
        if (input.payloadStore() != null) {
            var externalized = input.payloadStore().externalizeIfNeeded(input.childSessionId(), newSeq, msg);
            record.payloadJson = externalized.payloadJson();
            record.blobRef = externalized.blobRef();
            if (externalized.blobRef() != null) copiedPayloadRefs.add(externalized.blobRef());
        } else {
            record.payloadJson = MessageSerializer.toJson(msg);
        }
        record.inherited = Boolean.TRUE;
        record.createdAt = createdAt != null ? createdAt : input.now();
        return record;
    }

    private static SessionTurnRecord copyTurnRecord(SessionTurnRecord srcTurn, String childSessionId, String newTurnId,
                                                    long newTurnSeq, long firstSeq, long lastSeq) {
        var copy = new SessionTurnRecord();
        copy.id = newTurnId;
        copy.sessionId = childSessionId;
        copy.turnSeq = newTurnSeq;
        copy.status = SessionContextTurn.STATUS_COMPLETED;
        copy.displayUserSeqsJson = srcTurn.displayUserSeqsJson;
        copy.displayAgentSeq = srcTurn.displayAgentSeq;
        copy.firstLlmSeq = firstSeq;
        copy.lastLlmSeq = lastSeq;
        copy.rewound = Boolean.FALSE;
        copy.isLegacyBaseline = srcTurn.isLegacyBaseline;
        copy.createdAt = srcTurn.createdAt;
        copy.completedAt = srcTurn.completedAt;
        return copy;
    }

    private static SessionContextViewRecord buildViewRecord(ViewCloneSpec spec) {
        var copy = new SessionContextViewRecord();
        copy.id = UUID.randomUUID().toString();
        copy.sessionId = spec.childSessionId();
        copy.viewSeq = spec.newViewSeq();
        copy.afterTurnId = spec.newTurnId();
        copy.afterLlmSeq = spec.newAfterSeq();
        copy.viewType = spec.srcView().viewType;
        copy.syntheticMessagesJson = spec.syntheticJson();
        copy.keptMessageIdsJson = spec.keptIdsJson();
        copy.invalidatedByRewind = Boolean.FALSE;
        copy.createdAt = spec.srcView().createdAt;
        return copy;
    }

    private static Map<String, NavigableSet<Long>> splitCutoffsByTurn(List<SessionContextViewRecord> views) {
        var map = new HashMap<String, NavigableSet<Long>>();
        for (var view : views) {
            if (view.afterTurnId != null && view.afterLlmSeq != null) {
                map.computeIfAbsent(view.afterTurnId, k -> new TreeSet<>()).add(view.afterLlmSeq);
            }
        }
        return map;
    }

    private static List<TurnSegment> partitionByCutoffs(List<SessionLlmMessageRecord> records, NavigableSet<Long> cutoffs) {
        if (records.isEmpty()) return List.of();
        if (cutoffs == null || cutoffs.isEmpty()) {
            return List.of(new TurnSegment(records, maxSeqOf(records)));
        }
        var segments = new ArrayList<TurnSegment>();
        var current = new ArrayList<SessionLlmMessageRecord>();
        long prevBound = Long.MIN_VALUE;
        for (var bound : cutoffs) {
            for (var rec : records) {
                if (rec.seq != null && rec.seq > prevBound && rec.seq <= bound) current.add(rec);
            }
            if (!current.isEmpty()) {
                segments.add(new TurnSegment(List.copyOf(current), maxSeqOf(current)));
                current.clear();
            }
            prevBound = bound;
        }
        for (var rec : records) {
            if (rec.seq != null && rec.seq > prevBound) current.add(rec);
        }
        if (!current.isEmpty()) segments.add(new TurnSegment(List.copyOf(current), maxSeqOf(current)));
        return segments;
    }

    private static Long maxSeqOf(List<SessionLlmMessageRecord> records) {
        Long max = null;
        for (var r : records) {
            if (r.seq != null && (max == null || r.seq > max)) max = r.seq;
        }
        return max;
    }

    private static List<SessionTurnRecord> filterEligibleTurns(List<SessionTurnRecord> sourceTurns, long maxTurnSeq) {
        return sourceTurns.stream()
                .filter(t -> t != null && t.turnSeq != null && t.turnSeq <= maxTurnSeq
                        && t.toContextTurn().isEligibleForProjection())
                .sorted(Comparator.comparingLong(t -> t.turnSeq))
                .toList();
    }

    private static Map<String, List<SessionLlmMessageRecord>> groupMessagesByTurn(List<SessionLlmMessageRecord> messages,
                                                                                  long maxLlmSeq) {
        var byTurn = new HashMap<String, List<SessionLlmMessageRecord>>();
        messages.stream()
                .filter(m -> m != null && m.turnId != null && m.seq != null && m.seq <= maxLlmSeq)
                .sorted(Comparator.comparingLong(m -> m.seq))
                .forEach(m -> byTurn.computeIfAbsent(m.turnId, k -> new ArrayList<>()).add(m));
        return byTurn;
    }

    private static Map<String, SessionLlmMessageRecord> indexMessagesById(List<SessionLlmMessageRecord> messages) {
        var map = HashMap.<String, SessionLlmMessageRecord>newHashMap(messages.size());
        for (var msg : messages) {
            if (msg != null && msg.id != null) map.put(msg.id, msg);
        }
        return map;
    }

    private static List<SessionContextViewRecord> eligibleViews(CloneContextInput input) {
        return input.sourceViews().stream()
                .filter(v -> v != null && v.afterLlmSeq != null && v.afterLlmSeq <= input.anchorTurn().lastLlmSeq
                        && !Boolean.TRUE.equals(v.invalidatedByRewind))
                .sorted(Comparator.comparingLong(v -> v.viewSeq == null ? 0L : v.viewSeq))
                .toList();
    }

    private static List<Message> materializeTurnMessages(List<SessionLlmMessageRecord> records, CloneContextInput input) {
        var list = new ArrayList<Message>(records.size());
        for (var rec : records) {
            if (rec == null || rec.role == RoleType.SYSTEM) continue;
            var msg = materializeMessage(rec, input);
            if (msg != null) list.add(msg);
        }
        return list;
    }

    private static Message materializeMessage(SessionLlmMessageRecord rec, CloneContextInput input) {
        var payloadJson = SessionForkMediaHelper.rewriteMessagePayloadJson(
                rec.payloadJson, input.sourceSessionId(), input.childSessionId(),
                input.mediaIdMap(), input.copiedRefs());
        var msg = MessageSerializer.fromJson(payloadJson);
        if (msg == null) return null;
        if (rec.blobRef != null && !rec.blobRef.isBlank() && input.payloadStore() != null) {
            var resolved = input.payloadStore().readPayload(rec.blobRef);
            if (resolved == null) {
                throw new IllegalStateException("failed to load externalized message payload: " + rec.blobRef);
            }
            var rewritten = SessionForkMediaHelper.rewriteText(
                    resolved, input.sourceSessionId(), input.childSessionId(), input.mediaIdMap());
            msg.content = new ArrayList<>(MessageSerializer.decodeExternalizedContent(rewritten));
        }
        return msg;
    }

    private static List<Message> rewriteMessages(List<Message> messages, CloneContextInput input) {
        for (var msg : messages) {
            SessionForkMediaHelper.rewriteMessageInPlace(
                    msg, input.sourceSessionId(), input.childSessionId(), input.mediaIdMap(), input.copiedRefs());
        }
        return messages;
    }

    private static List<Message> stripSystem(List<Message> messages) {
        return messages.stream().filter(m -> m != null && m.role != RoleType.SYSTEM).toList();
    }

    static void cleanupPayloads(SessionContextPayloadStore payloadStore, List<String> copiedPayloadRefs) {
        if (payloadStore == null || copiedPayloadRefs == null || copiedPayloadRefs.isEmpty()) return;
        for (var ref : copiedPayloadRefs) {
            payloadStore.deletePayload(ref);
        }
    }

    private SessionForkCloner() {
    }

    record CloneContextInput(String sourceSessionId, String childSessionId, SessionTurnRecord anchorTurn,
                             List<SessionTurnRecord> sourceTurns, List<SessionLlmMessageRecord> sourceMessages,
                             List<SessionContextViewRecord> sourceViews, boolean foldTools,
                             Map<String, String> mediaIdMap, Map<String, SessionAttachmentRef> copiedRefs,
                             SessionContextPayloadStore payloadStore, ZonedDateTime now) { }

    public record ClonedContext(List<SessionTurnRecord> turns, List<SessionLlmMessageRecord> llmMessages,
                                List<SessionContextViewRecord> views, List<String> copiedPayloadRefs) { }

    private record ViewCloneSpec(SessionContextViewRecord srcView, String childSessionId, long newViewSeq,
                                 String newTurnId, long newAfterSeq, String syntheticJson, String keptIdsJson) { }

    private record TurnSegment(List<SessionLlmMessageRecord> records, Long maxSourceSeq) { }

    private record SeqRange(long firstSeq, long lastSeq) { }

    private record FoldedState(CloneContextInput input, List<SessionLlmMessageRecord> outMessages,
                               NavigableMap<Long, Long> oldSeqToNewSeq, List<String> copiedPayloadRefs) { }
}
