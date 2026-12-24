package ai.core.server.session.fork;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.domain.ChatMessage;
import ai.core.server.session.context.SessionLlmMessageRecord;
import ai.core.server.session.context.SessionTurnRecord;
import ai.core.session.context.MessageSerializer;
import ai.core.session.context.SessionContextTurn;
import ai.core.utils.JsonUtil;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Rewrites display messages and constructs legacy baseline turns/LLM records for session forks.
 *
 * @author xander
 */
final class SessionForkDisplayHelper {
    private static final int MAX_DISPLAY_TOOL_TEXT_CHARS = 32 * 1024;

    static SessionForkCloner.ClonedContext cloneFromLegacyDisplay(String childSessionId,
                                                                  List<ChatMessage> displayMessages,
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
        return new SessionForkCloner.ClonedContext(acc.turns, acc.llmMessages, List.of(), List.of());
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

    private SessionForkDisplayHelper() {
    }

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
