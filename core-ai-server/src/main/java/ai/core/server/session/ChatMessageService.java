package ai.core.server.session;

import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.CompressionEvent;
import ai.core.api.server.session.CustomEvent;
import ai.core.api.server.session.ReasoningCompleteEvent;
import ai.core.api.server.session.SandboxEvent;
import ai.core.api.server.session.ToolResultEvent;
import ai.core.api.server.session.ToolStartEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.api.server.session.ErrorEvent;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.ChatSession;
import ai.core.server.domain.ToolRef;
import ai.core.server.messaging.ChatMessageAttachments;
import core.framework.inject.Inject;
import core.framework.log.ActionLogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Persist chat messages and session metadata so the user can reopen past conversations.
 * Does not feed into LLM context — pure display-layer persistence.
 *
 * @author Xander
 */
public class ChatMessageService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChatMessageService.class);
    @Inject
    ChatMessageStore chatMessageStore;
    @Inject
    SessionRegistry sessionRegistry;

    private final ConcurrentMap<String, AtomicLong> seqBySession = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, TurnBuffer> bufferBySession = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Queue<Long>> pendingUserSeqsBySession = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, ConcurrentMap<String, Long>> userSeqByInputId = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, PersistedTurn> lastPersistedTurnBySession = new ConcurrentHashMap<>();
    public void writeUserMessage(String sessionId, String content) {
        var seq = persistUserMessageRow(sessionId, content);
        pendingUserSeqsBySession.computeIfAbsent(sessionId, k -> new ConcurrentLinkedQueue<>()).add(seq);
    }

    public long writeUserMessageForInput(String sessionId, String content, String inputId) {
        var seq = persistUserMessageRow(sessionId, content);
        if (inputId != null) {
            userSeqByInputId.computeIfAbsent(sessionId, k -> new ConcurrentHashMap<>()).put(inputId, seq);
        } else {
            pendingUserSeqsBySession.computeIfAbsent(sessionId, k -> new ConcurrentLinkedQueue<>()).add(seq);
        }
        return seq;
    }

    public void discardUserInputSeq(String sessionId, String inputId) {
        if (inputId == null) return;
        var map = userSeqByInputId.get(sessionId);
        if (map != null) map.remove(inputId);
    }

    private long persistUserMessageRow(String sessionId, String content) {
        var seq = nextSeq(sessionId);
        var msg = new ChatMessage();
        msg.id = UUID.randomUUID().toString();
        msg.sessionId = sessionId;
        msg.seq = seq;
        msg.role = "user";
        msg.content = content;
        msg.traceId = ActionLogContext.id();
        msg.createdAt = ZonedDateTime.now();
        insertWithRetry(msg, sessionId);
        sessionRegistry.recordUserMessage(sessionId, ChatMessageAttachments.shownText(msg));
        return msg.seq;
    }

    public PersistedTurn consumeLastPersistedTurn(String sessionId) {
        return lastPersistedTurnBySession.remove(sessionId);
    }

    public List<ChatMessage> history(String sessionId) {
        var query = new ChatMessageQuery();
        query.sessionId = sessionId;
        query.limit = null;
        return chatMessageStore.find(query);
    }

    /**
     * Newest page before an exclusive seq cursor, returned in ascending order. The extra row used
     * for has-more detection is the caller's responsibility.
     */
    public List<ChatMessage> historyPage(String sessionId, Long beforeSeq, int limit) {
        var query = new ChatMessageQuery();
        query.sessionId = sessionId;
        if (beforeSeq != null) query.maxSeq = beforeSeq - 1;
        query.limit = limit;
        query.sortField = "seq";
        query.ascending = false;
        var rows = new ArrayList<>(chatMessageStore.find(query));
        java.util.Collections.reverse(rows);
        return rows;
    }

    public long latestSeq(String sessionId) {
        return chatMessageStore.latestSeq(sessionId);
    }

    public ChatSession getSessionMeta(String sessionId) {
        return sessionRegistry.get(sessionId);
    }

    public String findSessionUserId(String sessionId) {
        ChatSession persisted = sessionRegistry.get(sessionId);
        return persisted != null ? persisted.userId : null;
    }

    public String findSessionAgentId(String sessionId) {
        ChatSession persisted = sessionRegistry.get(sessionId);
        return persisted != null ? persisted.agentId : null;
    }

    public List<ai.core.server.domain.AgentRunArtifact> artifacts(String sessionId) {
        var session = sessionRegistry.get(sessionId);
        return session != null ? session.artifacts : null;
    }

    public long countSessions(String userId, List<String> sources) {
        return countSessions(userId, sources, null);
    }

    public long countSessions(String userId, List<String> sources, List<String> agentIds) {
        return sessionRegistry.countSessions(userId, sources, agentIds);
    }

    public List<ChatSession> listSessions(String userId, List<String> sources, int offset, int limit) {
        return listSessions(userId, sources, null, offset, limit, "last_message_at");
    }

    // sortField controls the recency vs. stable ordering: the Chat sidebar passes "created_at" so active
    // sessions keep their position instead of jumping to the top, while the For You widget keeps "last_message_at".
    public List<ChatSession> listSessions(String userId, List<String> sources, int offset, int limit, String sortField) {
        return listSessions(userId, sources, null, offset, limit, sortField);
    }

    public List<ChatSession> listSessions(String userId, List<String> sources, List<String> agentIds, int offset, int limit, String sortField) {
        return sessionRegistry.listSessions(userId, sources, agentIds, offset, limit, sortField);
    }

    // soft-delete: mark session as deleted, but keep chat_messages rows for audit/trace.
    // returns true if hidden; false if not found or not owned by user.
    // A comparison session drags its pair sibling along: the pair reads as one conversation.
    public boolean softDeleteSession(String userId, String sessionId) {
        var deletedIds = softDeleteWithPair(userId, List.of(sessionId));
        return !deletedIds.isEmpty();
    }

    // batch soft-delete: returns the ids actually deleted (non-existent or non-owned ids are skipped),
    // so callers can safely run follow-up cleanup only on sessions the user truly owns. Comparison
    // pairs are expanded first so deleting the visible primary also hides the secondary.
    public List<String> batchSoftDelete(String userId, List<String> sessionIds) {
        return softDeleteWithPair(userId, sessionIds);
    }

    private List<String> softDeleteWithPair(String userId, List<String> sessionIds) {
        var targets = new LinkedHashSet<String>();
        for (var sessionId : sessionIds) {
            var session = sessionRegistry.get(sessionId);
            if (session != null && (userId == null || userId.equals(session.userId))) {
                targets.add(sessionId);
                for (var sibling : sessionRegistry.findByComparisonPairId(session.comparisonPairId)) {
                    targets.add(sibling.id);
                }
            }
        }
        var deletedIds = sessionRegistry.batchSoftDelete(userId, new ArrayList<>(targets));
        deletedIds.forEach(this::onSessionClosed);
        return deletedIds;
    }

    // user-initiated rename: trims/collapses whitespace, caps length, enforces ownership; a comparison
    // pair shares one title on both rows. returns true if updated; false if not found/owned/blank.
    public boolean updateSessionTitle(String userId, String sessionId, String title) {
        var updated = sessionRegistry.updateTitle(userId, sessionId, title);
        if (!updated) return false;
        var session = sessionRegistry.get(sessionId);
        if (session != null) {
            for (var sibling : sessionRegistry.findByComparisonPairId(session.comparisonPairId)) {
                if (!sibling.id.equals(sessionId)) sessionRegistry.updateTitle(userId, sibling.id, title);
            }
        }
        return true;
    }

    // per-chat switch for the session-completion notification
    public void updateSessionNotify(String userId, String sessionId, boolean enabled) {
        sessionRegistry.updateNotifyOnComplete(userId, sessionId, enabled);
    }

    public AgentEventListener listener(String sessionId) {
        return new PersistenceListener(sessionId, null);
    }

    public AgentEventListener listener(String sessionId, Supplier<List<String>> executedInputIdsSupplier) {
        return new PersistenceListener(sessionId, executedInputIdsSupplier);
    }

    /**
     * Last-resort save for a turn that was torn down without a turn-complete event: the buffered
     * reasoning and tool calls are all that survives of it, so write them out before
     * {@link #onSessionClosed} drops the buffer. A no-op in the normal case, where the terminal
     * event already consumed the buffer.
     */
    public void flushPendingTurn(String sessionId) {
        var buf = bufferBySession.remove(sessionId);
        if (buf == null || buf.isEmpty()) return;
        LOGGER.warn("persisting buffered turn content left behind by an interrupted turn, sessionId={}", sessionId);
        persistAgentMessage(sessionId, null, buf, null);
    }

    public void onSessionClosed(String sessionId) {
        seqBySession.remove(sessionId);
        bufferBySession.remove(sessionId);
        pendingUserSeqsBySession.remove(sessionId);
        userSeqByInputId.remove(sessionId);
        lastPersistedTurnBySession.remove(sessionId);
    }

    public void addLoadedTools(String sessionId, List<ToolRef> toolRefs) {
        sessionRegistry.addLoadedTools(sessionId, toolRefs);
    }

    public void addLoadedSkillIds(String sessionId, List<String> skillIds) {
        sessionRegistry.addLoadedSkillIds(sessionId, skillIds);
    }

    public void addLoadedSubAgentIds(String sessionId, List<String> agentIds) {
        sessionRegistry.addLoadedSubAgentIds(sessionId, agentIds);
    }

    public void removeLoadedSkillIds(String sessionId, List<String> skillIds) {
        sessionRegistry.removeLoadedSkillIds(sessionId, skillIds);
    }

    private long nextSeq(String sessionId) {
        var counter = seqBySession.computeIfAbsent(sessionId, this::seedSeq);
        return counter.incrementAndGet();
    }

    private AtomicLong seedSeq(String sessionId) {
        return new AtomicLong(chatMessageStore.latestSeq(sessionId));
    }

    private void insertWithRetry(ChatMessage msg, String sessionId) {
        if (chatMessageStore.insertIfAbsent(msg)) return;
        LOGGER.warn("duplicate seq detected, re-seeding counter and retrying, sessionId={}, seq={}", sessionId, msg.seq);
        seqBySession.remove(sessionId);
        msg.seq = nextSeq(sessionId);
        if (!chatMessageStore.insertIfAbsent(msg)) {
            throw new IllegalStateException("failed to persist chat message after reseeding, sessionId=" + sessionId);
        }
    }

    private TurnBuffer buffer(String sessionId) {
        return bufferBySession.computeIfAbsent(sessionId, k -> new TurnBuffer());
    }

    private void persistAgentMessage(String sessionId, String output, TurnBuffer buf, List<String> executedInputIds) {
        var userSeqs = resolveTurnUserSeqs(sessionId, executedInputIds);
        final long persistedSeq;
        try {
            var msg = new ChatMessage();
            msg.id = UUID.randomUUID().toString();
            msg.sessionId = sessionId;
            msg.seq = nextSeq(sessionId);
            msg.role = "agent";
            msg.content = output;
            msg.thinking = buf != null ? buf.thinking : null;
            msg.thinkingBlocks = buf != null && !buf.thinkingBlocks.isEmpty() ? List.copyOf(buf.thinkingBlocks) : null;
            msg.tools = buf != null && !buf.tools.isEmpty() ? List.copyOf(buf.tools.values()) : null;
            msg.events = buf != null && !buf.events.isEmpty() ? List.copyOf(buf.events) : null;
            msg.sandbox = buf != null ? buf.sandbox : null;
            msg.compression = buf != null ? buf.compression : null;
            msg.traceId = ActionLogContext.id();
            msg.createdAt = ZonedDateTime.now();
            insertWithRetry(msg, sessionId);
            persistedSeq = msg.seq;
            lastPersistedTurnBySession.put(sessionId, new PersistedTurn(userSeqs, persistedSeq));
        } catch (Exception e) {
            lastPersistedTurnBySession.put(sessionId, new PersistedTurn(userSeqs, null));
            LOGGER.warn("failed to persist agent message, sessionId={}", sessionId, e);
            return;
        }
        try {
            sessionRegistry.recordAgentMessage(sessionId);
        } catch (Exception e) {
            LOGGER.warn("failed to update session message count after persisting agent message, sessionId={}, seq={}",
                    sessionId, persistedSeq, e);
        }
    }

    private List<Long> resolveTurnUserSeqs(String sessionId, List<String> executedInputIds) {
        if (executedInputIds != null) {
            var bound = userSeqByInputId.get(sessionId);
            if (bound == null) return List.of();
            var resolved = new ArrayList<Long>(executedInputIds.size());
            for (var inputId : executedInputIds) {
                var seq = bound.remove(inputId);
                if (seq != null) resolved.add(seq);
            }
            return List.copyOf(resolved);
        }
        var queue = pendingUserSeqsBySession.get(sessionId);
        if (queue == null) return List.of();
        var resolved = new ArrayList<Long>();
        for (var seq = queue.poll(); seq != null; seq = queue.poll()) {
            resolved.add(seq);
        }
        return List.copyOf(resolved);
    }

    private class PersistenceListener implements AgentEventListener {
        private final String sessionId;
        private final Supplier<List<String>> executedInputIdsSupplier;

        PersistenceListener(String sessionId, Supplier<List<String>> executedInputIdsSupplier) {
            this.sessionId = sessionId;
            this.executedInputIdsSupplier = executedInputIdsSupplier;
        }

        @Override
        public void onReasoningComplete(ReasoningCompleteEvent event) {
            var buf = buffer(sessionId);
            var record = new ChatMessage.ThinkingRecord();
            record.text = event.reasoning;
            record.durationMs = event.durationMs;
            buf.thinkingBlocks.add(record);
            buf.thinking = buf.thinkingBlocks.stream()
                    .map(block -> block.text)
                    .filter(text -> text != null && !text.isBlank())
                    .collect(Collectors.joining("\n\n"));
        }

        @Override
        public void onToolStart(ToolStartEvent event) {
            var tc = buffer(sessionId).tools.computeIfAbsent(event.callId, k -> new ChatMessage.ToolCallRecord());
            tc.callId = event.callId;
            tc.name = event.toolName;
            tc.arguments = event.arguments;
            tc.toolType = event.toolType;
            tc.parentCallId = event.parentCallId;
        }

        @Override
        public void onToolResult(ToolResultEvent event) {
            var tc = buffer(sessionId).tools.computeIfAbsent(event.callId, k -> new ChatMessage.ToolCallRecord());
            tc.callId = event.callId;
            if (tc.name == null) tc.name = event.toolName;
            if (tc.toolType == null) tc.toolType = event.toolType;
            if (tc.parentCallId == null) tc.parentCallId = event.parentCallId;
            tc.result = event.result;
            tc.status = event.status;
            tc.durationMs = event.durationMs;
        }

        @Override
        public void onSandbox(SandboxEvent event) {
            var sandbox = new ChatMessage.SandboxRecord();
            sandbox.sandboxId = event.sandboxId;
            sandbox.sandboxType = event.type != null ? event.type.name().toLowerCase(Locale.ROOT) : null;
            sandbox.message = event.message;
            sandbox.durationMs = event.durationMs;
            sandbox.hostname = event.hostname;
            sandbox.ip = event.ip;
            sandbox.image = event.image;
            buffer(sessionId).sandbox = sandbox;
        }

        /** Only a finished compression belongs in the history — the started phase may still be skipped. */
        @Override
        public void onCompression(CompressionEvent event) {
            if (!Boolean.TRUE.equals(event.completed)) return;
            var compression = new ChatMessage.CompressionRecord();
            compression.beforeCount = event.beforeCount;
            compression.afterCount = event.afterCount;
            compression.contextTokens = event.contextTokens;
            compression.afterContextTokens = event.afterContextTokens;
            compression.maxContextTokens = event.maxContextTokens;
            compression.triggerThreshold = event.triggerThreshold;
            buffer(sessionId).compression = compression;
        }

        @Override
        public void onCustomEvent(CustomEvent event) {
            var record = new ChatMessage.EventRecord();
            record.name = event.name;
            record.data = event.data;
            record.card = event.card;
            record.callId = event.callId;
            buffer(sessionId).events.add(record);
        }

        @Override
        public void onTurnComplete(TurnCompleteEvent event) {
            var inputIds = executedInputIdsSupplier != null ? executedInputIdsSupplier.get() : null;
            persistAgentMessage(sessionId, event.output, bufferBySession.remove(sessionId), inputIds);
        }

        /** A failed turn still leaves its trace in the history — otherwise a reload shows the user's question answered by silence. */
        @Override
        public void onError(ErrorEvent event) {
            var inputIds = executedInputIdsSupplier != null ? executedInputIdsSupplier.get() : null;
            persistAgentMessage(sessionId, "Error: " + (event.message == null ? "turn failed" : event.message),
                    bufferBySession.remove(sessionId), inputIds);
        }
    }

    public record PersistedTurn(List<Long> userSeqs, Long agentSeq) {
    }

    private static final class TurnBuffer {
        String thinking;
        final List<ChatMessage.ThinkingRecord> thinkingBlocks = new ArrayList<>();
        final Map<String, ChatMessage.ToolCallRecord> tools = new LinkedHashMap<>();
        final List<ChatMessage.EventRecord> events = new CopyOnWriteArrayList<>();
        ChatMessage.SandboxRecord sandbox;
        ChatMessage.CompressionRecord compression;

        boolean isEmpty() {
            return thinking == null && sandbox == null && compression == null && tools.isEmpty() && events.isEmpty() && thinkingBlocks.isEmpty();
        }
    }

}
