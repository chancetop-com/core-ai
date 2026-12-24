package ai.core.server.session.context;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.domain.ChatMessage;
import ai.core.session.context.MessageSerializer;
import ai.core.session.context.SessionContextTurn;
import ai.core.utils.JsonUtil;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Materializes pre-V80 display chat history into baseline session turns and LLM messages.
 *
 * @author xander
 */
final class LegacyBaselineMaterializer {
    private static int findLastAgentIndex(List<ChatMessage> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            if ("agent".equals(history.get(i).role)) return i;
        }
        return -1;
    }

    private static List<Message> collectGroupMessages(List<ChatMessage> userRecords, ChatMessage agentRecord) {
        var result = new ArrayList<Message>(userRecords.size() + 1);
        for (var user : userRecords) {
            if (user.content != null && !user.content.isBlank()) {
                result.add(Message.of(RoleType.USER, user.content));
            }
        }
        if (agentRecord.content != null && !agentRecord.content.isBlank()) {
            result.add(Message.of(RoleType.ASSISTANT, agentRecord.content));
        }
        return result;
    }

    static List<BaselineMessage> materialize(String sessionId, SessionContextRecorder.Deps deps, LongSupplier seqAllocator) {
        if (deps.chatMessageService() == null) return List.of();
        var history = deps.chatMessageService().history(sessionId);
        if (history == null || history.isEmpty()) return List.of();
        int lastAgentIdx = findLastAgentIndex(history);
        if (lastAgentIdx < 0) return List.of();
        var slice = history.subList(0, lastAgentIdx + 1);
        var materialized = new ArrayList<BaselineMessage>();
        deps.turnStore().runInTransaction(() -> {
            if (deps.turnStore().hasAnyTurns(sessionId)) return;
            var pendingUsers = new ArrayList<ChatMessage>();
            for (var record : slice) {
                if ("user".equals(record.role)) {
                    pendingUsers.add(record);
                } else if ("agent".equals(record.role)) {
                    materializeTurn(sessionId, deps, seqAllocator, pendingUsers, record, materialized);
                    pendingUsers.clear();
                }
            }
        });
        return materialized;
    }

    private static void materializeTurn(String sessionId, SessionContextRecorder.Deps deps, LongSupplier seqAllocator,
                                        List<ChatMessage> userRecords, ChatMessage agentRecord,
                                        List<BaselineMessage> materialized) {
        var groupMessages = collectGroupMessages(userRecords, agentRecord);
        if (groupMessages.isEmpty() || agentRecord.seq == null) return;
        var turn = new SessionTurnRecord();
        turn.id = UUID.randomUUID().toString();
        turn.sessionId = sessionId;
        turn.turnSeq = deps.turnStore().nextTurnSeq(sessionId);
        turn.status = SessionContextTurn.STATUS_RUNNING;
        turn.isLegacyBaseline = Boolean.TRUE;
        turn.createdAt = agentRecord.createdAt != null ? agentRecord.createdAt : ZonedDateTime.now();
        deps.turnStore().insert(turn);

        var batch = new ArrayList<SessionLlmMessageRecord>(groupMessages.size());
        Long firstSeq = null;
        Long lastSeq = null;
        for (var message : groupMessages) {
            long seq = seqAllocator.getAsLong();
            var llmRecord = buildRecord(sessionId, turn, seq, message, deps.payloadStore());
            batch.add(llmRecord);
            materialized.add(new BaselineMessage(message.role, message.getJoinedTextContent(), llmRecord.id, seq));
            if (firstSeq == null) firstSeq = seq;
            lastSeq = seq;
        }
        deps.messageStore().insertBatch(batch);

        var userSeqs = userRecords.stream().map(r -> r.seq).filter(seq -> seq != null).toList();
        var userSeqsJson = userSeqs.isEmpty() ? null : JsonUtil.toJson(userSeqs);
        var completion = new SessionTurnStore.TurnCompletion(
                userSeqsJson, agentRecord.seq, firstSeq, lastSeq, turn.createdAt);
        deps.turnStore().markCompleted(sessionId, turn.id, completion);
    }

    private static SessionLlmMessageRecord buildRecord(String sessionId, SessionTurnRecord turn, long seq,
                                                       Message message, SessionContextPayloadStore payloadStore) {
        var llmRecord = new SessionLlmMessageRecord();
        llmRecord.id = UUID.randomUUID().toString();
        llmRecord.sessionId = sessionId;
        llmRecord.turnId = turn.id;
        llmRecord.seq = seq;
        llmRecord.role = message.role;
        llmRecord.schemaVersion = SessionLlmMessageRecord.CURRENT_SCHEMA_VERSION;
        var externalized = payloadStore != null
                ? payloadStore.externalizeIfNeeded(sessionId, seq, message)
                : new SessionContextPayloadStore.ExternalizedPayload(MessageSerializer.toJson(message), null);
        llmRecord.payloadJson = externalized.payloadJson();
        llmRecord.blobRef = externalized.blobRef();
        llmRecord.inherited = Boolean.FALSE;
        llmRecord.createdAt = turn.createdAt;
        return llmRecord;
    }

    private LegacyBaselineMaterializer() {
    }

    record BaselineMessage(RoleType role, String text, String id, long seq) {
    }
}
