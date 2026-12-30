package ai.core.server.session.fork;

import ai.core.llm.domain.RoleType;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRunArtifact;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.ChatSession;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.SessionAttachmentRef;
import ai.core.server.domain.SessionAttachmentRefRepository;
import ai.core.server.domain.ToolRef;
import ai.core.server.session.ChatMessageQuery;
import ai.core.server.session.ChatMessageStore;
import ai.core.server.session.ChatSessionQuery;
import ai.core.server.session.ChatSessionStore;
import ai.core.server.session.context.SessionContextViewRecord;
import ai.core.server.session.context.SessionContextViewStore;
import ai.core.server.session.context.SessionLlmMessageRecord;
import ai.core.server.session.context.SessionLlmMessageStore;
import ai.core.server.session.context.SessionTurnRecord;
import ai.core.server.session.context.SessionTurnStore;
import ai.core.session.context.SessionContextTurn;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * In-memory test doubles shared by session fork unit tests.
 *
 * @author xander
 */
final class SessionForkTestDoubles {
    static AgentDefinition agentDef(String id, String userId) {
        var def = new AgentDefinition();
        def.id = id;
        def.name = id;
        def.userId = userId;
        def.type = DefinitionType.AGENT;
        return def;
    }

    static ChatMessage displayMsg(String sessionId, long seq, String role, String content, String traceId) {
        var msg = new ChatMessage();
        msg.id = sessionId + "-d-" + seq;
        msg.sessionId = sessionId;
        msg.seq = seq;
        msg.role = role;
        msg.content = content;
        msg.traceId = traceId;
        msg.createdAt = ZonedDateTime.now();
        return msg;
    }

    static SessionTurnRecord turnRecord(String sessionId, String id, long turnSeq, long agentSeq,
                                        long firstSeq, long lastSeq) {
        var now = ZonedDateTime.now();
        var t = new SessionTurnRecord();
        t.id = id;
        t.sessionId = sessionId;
        t.turnSeq = turnSeq;
        t.status = SessionContextTurn.STATUS_COMPLETED;
        t.displayAgentSeq = agentSeq;
        t.firstLlmSeq = firstSeq;
        t.lastLlmSeq = lastSeq;
        t.rewound = Boolean.FALSE;
        t.isLegacyBaseline = Boolean.FALSE;
        t.createdAt = now;
        t.completedAt = now;
        return t;
    }

    static SessionLlmMessageRecord llmRecord(String sessionId, String id, String turnId, long seq,
                                             RoleType role, String payloadJson) {
        var r = new SessionLlmMessageRecord();
        r.id = id;
        r.sessionId = sessionId;
        r.turnId = turnId;
        r.seq = seq;
        r.role = role;
        r.payloadJson = payloadJson;
        r.createdAt = ZonedDateTime.now();
        return r;
    }

    @SuppressFBWarnings("RFI_SET_ACCESSIBLE")
    static void injectField(Object target, String fieldName, Object value) {
        try {
            var field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private SessionForkTestDoubles() {
    }

    static final class InMemorySessionStore implements ChatSessionStore {
        private final Map<String, ChatSession> map = new HashMap<>();

        @Override
        public Optional<ChatSession> get(String id) {
            return Optional.ofNullable(map.get(id));
        }

        @Override
        public boolean insertIfAbsent(ChatSession session) {
            return map.putIfAbsent(session.id, session) == null;
        }

        @Override
        public void upsert(ChatSession session) {
            map.put(session.id, session);
        }

        @Override
        public List<ChatSession> find(ChatSessionQuery request) {
            return map.values().stream()
                    .filter(s -> (request.includeDeleted || s.deletedAt == null)
                            && (request.includeInternalDerived || !ChatSession.isInternalDerived(s)))
                    .toList();
        }

        @Override
        public long count(ChatSessionQuery request) {
            return find(request).size();
        }

        @Override
        public void recordComparison(String id, String comparisonId, String comparisonVariant, String comparisonPairId) {
        }

        @Override
        public void recordUserMessage(String id, String titleIfAbsent, ZonedDateTime now) {
        }

        @Override
        public void recordAgentMessage(String id, ZonedDateTime now) {
        }

        @Override
        public void addLoadedTools(String id, List<ToolRef> refs) {
        }

        @Override
        public void addLoadedSkillIds(String id, List<String> skillIds) {
        }

        @Override
        public void addLoadedSubAgentIds(String id, List<String> agentIds) {
        }

        @Override
        public void removeLoadedSkillIds(String id, List<String> skillIds) {
        }

        @Override
        public void appendArtifact(String id, AgentRunArtifact artifact) {
        }

        @Override
        public void updateTitle(String id, String title) {
        }

        @Override
        public void updateNotifyOnComplete(String id, boolean enabled) {
        }

        @Override
        public boolean softDelete(String id, ZonedDateTime at) {
            var s = map.get(id);
            if (s == null) return false;
            s.deletedAt = at;
            return true;
        }
    }

    static final class InMemoryMessageStore implements ChatMessageStore {
        private final List<ChatMessage> list = new ArrayList<>();

        @Override
        public Optional<ChatMessage> get(String id) {
            return list.stream().filter(m -> id.equals(m.id)).findFirst();
        }

        @Override
        public boolean insertIfAbsent(ChatMessage message) {
            list.add(message);
            return true;
        }

        @Override
        public long latestSeq(String sessionId) {
            return list.stream().filter(m -> m.seq != null && sessionId.equals(m.sessionId))
                    .mapToLong(m -> m.seq).max().orElse(0L);
        }

        @Override
        public List<ChatMessage> find(ChatMessageQuery request) {
            var stream = list.stream().filter(m -> request.sessionId == null || request.sessionId.equals(m.sessionId));
            if (request.maxSeq != null) stream = stream.filter(m -> m.seq != null && m.seq <= request.maxSeq);
            var comparator = Comparator.comparingLong((ChatMessage m) -> m.seq == null ? 0L : m.seq);
            if (!request.ascending) comparator = comparator.reversed();
            var ordered = stream.sorted(comparator).toList();
            return request.limit != null && request.limit > 0 && ordered.size() > request.limit
                    ? ordered.subList(0, request.limit) : ordered;
        }

        @Override
        public long count(ChatMessageQuery request) {
            return find(request).size();
        }
    }

    static final class InMemoryTurnStore implements SessionTurnStore {
        private final List<SessionTurnRecord> turns = new ArrayList<>();

        @Override
        public void insert(SessionTurnRecord turn) {
            turns.add(turn);
        }

        @Override
        public void markCompleted(String sessionId, String turnId, TurnCompletion completion) {
        }

        @Override
        public void markTerminal(String sessionId, String turnId, String status, ZonedDateTime completedAt) {
        }

        @Override
        public void markRewound(String sessionId, String turnId) {
        }

        @Override
        public long nextTurnSeq(String sessionId) {
            return turns.stream().filter(t -> sessionId.equals(t.sessionId)).count() + 1;
        }

        @Override
        public List<SessionTurnRecord> listBySession(String sessionId) {
            return turns.stream().filter(t -> sessionId.equals(t.sessionId))
                    .sorted(Comparator.comparingLong(t -> t.turnSeq == null ? 0L : t.turnSeq)).toList();
        }

        @Override
        public Optional<SessionTurnRecord> findByDisplayAgentSeq(String sessionId, long displayAgentSeq) {
            return turns.stream().filter(t -> sessionId.equals(t.sessionId)
                    && Long.valueOf(displayAgentSeq).equals(t.displayAgentSeq)).findFirst();
        }

        @Override
        public boolean hasAnyTurns(String sessionId) {
            return turns.stream().anyMatch(t -> sessionId.equals(t.sessionId));
        }

        @Override
        public void deleteBySession(String sessionId) {
            turns.removeIf(t -> sessionId.equals(t.sessionId));
        }
    }

    static final class InMemoryLlmStore implements SessionLlmMessageStore {
        private final List<SessionLlmMessageRecord> list = new ArrayList<>();

        @Override
        public void insert(SessionLlmMessageRecord record) {
            list.add(record);
        }

        @Override
        public void insertBatch(List<SessionLlmMessageRecord> records) {
            list.addAll(records);
        }

        @Override
        public long nextSeq(String sessionId) {
            return list.stream().filter(m -> sessionId.equals(m.sessionId)).count() + 1;
        }

        @Override
        public List<SessionLlmMessageRecord> listBySession(String sessionId) {
            return list.stream().filter(m -> sessionId.equals(m.sessionId))
                    .sorted(Comparator.comparingLong(m -> m.seq == null ? 0L : m.seq)).toList();
        }

        @Override
        public void deleteBySession(String sessionId) {
            list.removeIf(m -> sessionId.equals(m.sessionId));
        }
    }

    static final class InMemoryViewStore implements SessionContextViewStore {
        private final List<SessionContextViewRecord> list = new ArrayList<>();

        @Override
        public void insert(SessionContextViewRecord record) {
            list.add(record);
        }

        @Override
        public long nextViewSeq(String sessionId) {
            return list.stream().filter(v -> sessionId.equals(v.sessionId)).count() + 1;
        }

        @Override
        public List<SessionContextViewRecord> listBySession(String sessionId) {
            return list.stream().filter(v -> sessionId.equals(v.sessionId))
                    .sorted(Comparator.comparingLong(v -> v.viewSeq == null ? 0L : v.viewSeq)).toList();
        }

        @Override
        public void invalidateAfter(String sessionId, String afterTurnId, Long fromLlmSeq) {
        }

        @Override
        public void deleteBySession(String sessionId) {
            list.removeIf(v -> sessionId.equals(v.sessionId));
        }
    }

    static final class InMemoryIdempotencyStore implements SessionForkIdempotencyStore {
        private final Map<String, Record> map = new HashMap<>();

        @Override
        public Optional<Record> find(String userId, String sourceSessionId, String idempotencyKey) {
            return Optional.ofNullable(map.get(userId + "|" + sourceSessionId + "|" + idempotencyKey));
        }

        @Override
        public boolean insertIfAbsent(Record record) {
            var key = record.userId() + "|" + record.sourceSessionId() + "|" + record.idempotencyKey();
            return map.putIfAbsent(key, record) == null;
        }
    }

    static final class InMemoryAttachmentRepo implements SessionAttachmentRefRepository {
        private final Map<String, SessionAttachmentRef> refs = new HashMap<>();

        @Override
        public void insert(SessionAttachmentRef reference) {
            refs.put(reference.id, reference);
        }

        @Override
        public boolean insertIfAbsent(SessionAttachmentRef reference) {
            return refs.putIfAbsent(reference.id, reference) == null;
        }

        @Override
        public SessionAttachmentRef findOwned(String referenceId, String sessionId, String userId) {
            var r = refs.get(referenceId);
            return r != null && sessionId.equals(r.sessionId) && userId.equals(r.userId) ? r : null;
        }

        @Override
        public List<SessionAttachmentRef> findOwnedByPrefix(String prefix, String sessionId, String userId) {
            return List.of();
        }

        @Override
        public List<SessionAttachmentRef> findOwnedVideos(String sessionId, String userId) {
            return List.of();
        }

        @Override
        public void attachFile(String referenceId, String fileId) {
        }

        @Override
        public List<SessionAttachmentRef> findAllBySource(String sessionId, String userId, String container, String blobName) {
            return List.of();
        }

        @Override
        public List<SessionAttachmentRef> findSandboxAttachments(String sessionId, String userId) {
            return List.of();
        }

        @Override
        public List<SessionAttachmentRef> findOwnedMedia(String sessionId, String userId) {
            return refs.values().stream()
                    .filter(r -> sessionId.equals(r.sessionId) && userId.equals(r.userId)
                            && SessionAttachmentRef.KIND_MEDIA.equals(r.kind))
                    .toList();
        }

        @Override
        public List<SessionAttachmentRef> findExpiredMedia(ZonedDateTime cutoff, int limit) {
            return List.of();
        }

        @Override
        public void delete(String referenceId) {
            refs.remove(referenceId);
        }
    }
}
