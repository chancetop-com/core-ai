package ai.core.server.session.fork;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.domain.ChatMessage;
import ai.core.server.session.context.SessionContextPayloadStore;
import ai.core.server.session.context.SessionContextViewRecord;
import ai.core.server.session.context.SessionLlmMessageRecord;
import ai.core.server.session.context.SessionTurnRecord;
import ai.core.session.context.MessageSerializer;
import ai.core.session.context.SessionContextTurn;
import ai.core.session.context.ToolHistoryFolder;
import ai.core.utils.JsonUtil;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Clones immutable context records and display messages for a forked session, handling
 * ID remapping, tool folding on agent switch/detach, legacy baseline construction, and
 * display JSONB identity rewriting.
 *
 * @author xander
 */
final class SessionForkCloner {
    private static final int MAX_DISPLAY_TOOL_TEXT_CHARS = 32 * 1024;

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

    static ClonedContext cloneFromLegacyDisplay(String childSessionId, List<ChatMessage> displayMessages,
                                                ZonedDateTime now) {
        var acc = new LegacyAccumulator(childSessionId, now);
        for (var msg : displayMessages) {
            if (msg == null || msg.content == null || msg.content.isBlank()) continue;
            if ("user".equals(msg.role)) {
                if (msg.seq != null) acc.pendingUserSeqs.add(msg.seq);
                acc.currentTurnMessages.add(msg);
                continue;
            }
            if (!"agent".equals(msg.role)) continue;
            acc.currentTurnMessages.add(msg);
            acc.commitTurn(msg);
        }
        return new ClonedContext(acc.turns, acc.llmMessages, List.of(), List.of());
    }

    static List<ChatMessage> rewriteDisplayMessages(String sourceSessionId, String childSessionId,
                                                    List<ChatMessage> sourceMessages, Map<String, String> mediaIdMap) {
        var result = new ArrayList<ChatMessage>(sourceMessages.size());
        for (var source : sourceMessages) {
            if (source == null) continue;
            var json = SessionForkMediaHelper.rewriteText(JsonUtil.toJson(source), sourceSessionId, childSessionId, mediaIdMap);
            var copy = JsonUtil.fromJson(ChatMessage.class, json);
            copy.id = UUID.randomUUID().toString();
            copy.sessionId = childSessionId;
            copy.traceId = null;
            truncateToolBodies(copy);
            result.add(copy);
        }
        return result;
    }

    private static ClonedContext cloneStructuredDirect(CloneContextInput input, List<String> copiedPayloadRefs) {
        var eligibleTurns = filterEligibleTurns(input.sourceTurns(), input.anchorTurn().turnSeq);
        var messagesByTurn = groupMessagesByTurn(input.sourceMessages(), input.anchorTurn().lastLlmSeq);
        var clonedTurns = new ArrayList<SessionTurnRecord>(eligibleTurns.size());
        var clonedMessages = new ArrayList<SessionLlmMessageRecord>();
        var oldToNewTurnId = HashMap.<String, String>newHashMap(eligibleTurns.size());
        var oldToNewMsgId = HashMap.<String, String>newHashMap(input.sourceMessages().size());
        var newLastSeqByOldTurnId = HashMap.<String, Long>newHashMap(eligibleTurns.size());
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
                if (firstSeq == null) firstSeq = nextLlmSeq;
                lastSeq = nextLlmSeq;
            }
            if (firstSeq == null) continue;
            nextTurnSeq++;
            clonedTurns.add(copyTurnRecord(srcTurn, input.childSessionId(), newTurnId, nextTurnSeq, firstSeq, lastSeq));
            oldToNewTurnId.put(srcTurn.id, newTurnId);
            newLastSeqByOldTurnId.put(srcTurn.id, lastSeq);
        }

        var clonedViews = cloneDirectViews(input, oldToNewTurnId, oldToNewMsgId, newLastSeqByOldTurnId);
        return new ClonedContext(clonedTurns, clonedMessages, clonedViews, copiedPayloadRefs);
    }

    private static ClonedContext cloneStructuredFolded(CloneContextInput input, List<String> copiedPayloadRefs) {
        var eligibleTurns = filterEligibleTurns(input.sourceTurns(), input.anchorTurn().turnSeq);
        var messagesByTurn = groupMessagesByTurn(input.sourceMessages(), input.anchorTurn().lastLlmSeq);
        var sourceById = indexMessagesById(input.sourceMessages());
        var clonedTurns = new ArrayList<SessionTurnRecord>(eligibleTurns.size());
        var clonedMessages = new ArrayList<SessionLlmMessageRecord>();
        var oldToNewTurnId = HashMap.<String, String>newHashMap(eligibleTurns.size());
        var newLastSeqByOldTurnId = HashMap.<String, Long>newHashMap(eligibleTurns.size());
        long nextTurnSeq = 0L;
        long nextLlmSeq = 0L;

        for (var srcTurn : eligibleTurns) {
            var materialized = materializeTurnMessages(messagesByTurn.getOrDefault(srcTurn.id, List.of()), input);
            var folded = ToolHistoryFolder.fold(materialized);
            if (folded.isEmpty()) continue;
            var newTurnId = UUID.randomUUID().toString();
            Long firstSeq = null;
            Long lastSeq = null;
            for (var msg : folded) {
                nextLlmSeq++;
                var record = buildFoldedRecord(msg, input, newTurnId, nextLlmSeq, srcTurn.createdAt, copiedPayloadRefs);
                clonedMessages.add(record);
                if (firstSeq == null) firstSeq = nextLlmSeq;
                lastSeq = nextLlmSeq;
            }
            nextTurnSeq++;
            clonedTurns.add(copyTurnRecord(srcTurn, input.childSessionId(), newTurnId, nextTurnSeq, firstSeq, lastSeq));
            oldToNewTurnId.put(srcTurn.id, newTurnId);
            newLastSeqByOldTurnId.put(srcTurn.id, lastSeq);
        }

        var clonedViews = cloneFoldedViews(input, sourceById, oldToNewTurnId, newLastSeqByOldTurnId);
        return new ClonedContext(clonedTurns, clonedMessages, clonedViews, copiedPayloadRefs);
    }

    private static List<SessionContextViewRecord> cloneDirectViews(CloneContextInput input,
                                                                   Map<String, String> oldToNewTurnId,
                                                                   Map<String, String> oldToNewMsgId,
                                                                   Map<String, Long> newLastSeqByOldTurnId) {
        var result = new ArrayList<SessionContextViewRecord>();
        long nextViewSeq = 0L;
        for (var srcView : eligibleViews(input)) {
            var newTurnId = oldToNewTurnId.get(srcView.afterTurnId);
            var newAfterSeq = newLastSeqByOldTurnId.get(srcView.afterTurnId);
            if (newTurnId == null || newAfterSeq == null) continue;
            var synthetic = stripSystem(MessageSerializer.fromJsonList(srcView.syntheticMessagesJson));
            var remappedKept = new ArrayList<String>();
            for (var oldId : MessageSerializer.fromStringListJson(srcView.keptMessageIdsJson)) {
                var mapped = oldToNewMsgId.get(oldId);
                if (mapped != null) remappedKept.add(mapped);
            }
            nextViewSeq++;
            result.add(buildViewRecord(new ViewCloneSpec(srcView, input.childSessionId(), nextViewSeq,
                    newTurnId, newAfterSeq, MessageSerializer.toJsonList(synthetic),
                    MessageSerializer.toStringListJson(remappedKept))));
        }
        return result;
    }

    private static List<SessionContextViewRecord> cloneFoldedViews(CloneContextInput input,
                                                                   Map<String, SessionLlmMessageRecord> sourceById,
                                                                   Map<String, String> oldToNewTurnId,
                                                                   Map<String, Long> newLastSeqByOldTurnId) {
        var result = new ArrayList<SessionContextViewRecord>();
        long nextViewSeq = 0L;
        for (var srcView : eligibleViews(input)) {
            var newTurnId = oldToNewTurnId.get(srcView.afterTurnId);
            var newAfterSeq = newLastSeqByOldTurnId.get(srcView.afterTurnId);
            if (newTurnId == null || newAfterSeq == null) continue;
            var combined = new ArrayList<Message>(stripSystem(MessageSerializer.fromJsonList(srcView.syntheticMessagesJson)));
            for (var oldId : MessageSerializer.fromStringListJson(srcView.keptMessageIdsJson)) {
                var keptRecord = sourceById.get(oldId);
                if (keptRecord == null || keptRecord.role == RoleType.SYSTEM) continue;
                var msg = materializeMessage(keptRecord, input);
                if (msg != null) combined.add(msg);
            }
            var foldedSynthetic = ToolHistoryFolder.fold(combined);
            nextViewSeq++;
            result.add(buildViewRecord(new ViewCloneSpec(srcView, input.childSessionId(), nextViewSeq,
                    newTurnId, newAfterSeq, MessageSerializer.toJsonList(foldedSynthetic),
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
        record.payloadJson = SessionForkMediaHelper.rewriteText(
                srcMsg.payloadJson, input.sourceSessionId(), input.childSessionId(), input.mediaIdMap());
        if (srcMsg.blobRef != null && !srcMsg.blobRef.isBlank() && input.payloadStore() != null) {
            var copiedRef = input.payloadStore().copyPayload(srcMsg.blobRef, input.childSessionId(), newSeq);
            record.blobRef = copiedRef;
            copiedPayloadRefs.add(copiedRef);
        }
        record.inherited = Boolean.TRUE;
        record.createdAt = srcMsg.createdAt != null ? srcMsg.createdAt : input.now();
        return record;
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
        var payloadJson = SessionForkMediaHelper.rewriteText(
                rec.payloadJson, input.sourceSessionId(), input.childSessionId(), input.mediaIdMap());
        var msg = MessageSerializer.fromJson(payloadJson);
        if (msg == null) return null;
        if (rec.blobRef != null && !rec.blobRef.isBlank() && input.payloadStore() != null) {
            var resolved = input.payloadStore().readPayload(rec.blobRef);
            if (resolved != null) {
                msg.content = new ArrayList<>(MessageSerializer.decodeExternalizedContent(resolved));
            }
        }
        return msg;
    }

    private static List<Message> stripSystem(List<Message> messages) {
        return messages.stream().filter(m -> m != null && m.role != RoleType.SYSTEM).toList();
    }

    private static void truncateToolBodies(ChatMessage message) {
        if (message.tools == null || message.tools.isEmpty()) return;
        for (var tool : message.tools) {
            if (tool == null) continue;
            if (tool.arguments != null && tool.arguments.length() > MAX_DISPLAY_TOOL_TEXT_CHARS) {
                tool.arguments = tool.arguments.substring(0, MAX_DISPLAY_TOOL_TEXT_CHARS) + "...[truncated]";
            }
            if (tool.result != null && tool.result.length() > MAX_DISPLAY_TOOL_TEXT_CHARS) {
                tool.result = tool.result.substring(0, MAX_DISPLAY_TOOL_TEXT_CHARS) + "...[truncated]";
            }
        }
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
                             Map<String, String> mediaIdMap, SessionContextPayloadStore payloadStore,
                             ZonedDateTime now) { }

    record ClonedContext(List<SessionTurnRecord> turns, List<SessionLlmMessageRecord> llmMessages,
                         List<SessionContextViewRecord> views, List<String> copiedPayloadRefs) { }

    private record ViewCloneSpec(SessionContextViewRecord srcView, String childSessionId, long newViewSeq,
                                 String newTurnId, long newAfterSeq, String syntheticJson, String keptIdsJson) { }

    private static final class LegacyAccumulator {
        final String childSessionId;
        final ZonedDateTime now;
        final List<SessionTurnRecord> turns = new ArrayList<>();
        final List<SessionLlmMessageRecord> llmMessages = new ArrayList<>();
        final List<Long> pendingUserSeqs = new ArrayList<>();
        final List<ChatMessage> currentTurnMessages = new ArrayList<>();
        long turnSeq;
        long llmSeq;

        LegacyAccumulator(String childSessionId, ZonedDateTime now) {
            this.childSessionId = childSessionId;
            this.now = now;
        }

        void commitTurn(ChatMessage agentMsg) {
            turnSeq++;
            var turnId = UUID.randomUUID().toString();
            Long firstSeq = null;
            for (var item : currentTurnMessages) {
                llmSeq++;
                var role = "user".equals(item.role) ? RoleType.USER : RoleType.ASSISTANT;
                var record = new SessionLlmMessageRecord();
                record.id = UUID.randomUUID().toString();
                record.sessionId = childSessionId;
                record.turnId = turnId;
                record.seq = llmSeq;
                record.role = role;
                record.schemaVersion = SessionLlmMessageRecord.CURRENT_SCHEMA_VERSION;
                record.payloadJson = MessageSerializer.toJson(Message.of(role, item.content));
                record.inherited = Boolean.TRUE;
                record.createdAt = item.createdAt != null ? item.createdAt : now;
                llmMessages.add(record);
                if (firstSeq == null) firstSeq = llmSeq;
            }
            var turn = new SessionTurnRecord();
            turn.id = turnId;
            turn.sessionId = childSessionId;
            turn.turnSeq = turnSeq;
            turn.status = SessionContextTurn.STATUS_COMPLETED;
            turn.displayUserSeqsJson = pendingUserSeqs.isEmpty() ? null : JsonUtil.toJson(pendingUserSeqs);
            turn.displayAgentSeq = agentMsg.seq;
            turn.firstLlmSeq = firstSeq;
            turn.lastLlmSeq = llmSeq;
            turn.rewound = Boolean.FALSE;
            turn.isLegacyBaseline = Boolean.TRUE;
            turn.createdAt = agentMsg.createdAt != null ? agentMsg.createdAt : now;
            turn.completedAt = turn.createdAt;
            turns.add(turn);
            pendingUserSeqs.clear();
            currentTurnMessages.clear();
        }
    }
}
