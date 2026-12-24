package ai.core.cli.appserver;

import ai.core.agent.Agent;
import ai.core.llm.domain.RoleType;
import ai.core.session.InProcessAgentSession;
import ai.core.session.SessionLock;
import ai.core.session.TurnPersistence;
import ai.core.session.transcript.LlmContextLogRecorder;
import ai.core.session.transcript.TranscriptReader;
import ai.core.session.transcript.TranscriptRecorder;
import ai.core.utils.JsonUtil;
import ai.core.utils.MessageTokenCounterUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ConcurrentModificationException;
import java.util.List;

/**
 * One live engine session: the agent, its {@link InProcessAgentSession} and the headless equivalents
 * of the REPL control-plane commands (stats / export / compact / undo).
 *
 * @author stephen
 */
public class EngineSession {
    private static final Logger LOGGER = LoggerFactory.getLogger(EngineSession.class);

    private final String id;
    private final Agent agent;
    private final InProcessAgentSession session;
    private final SessionLock lock;
    private final TranscriptRecorder recorder;
    private final TranscriptReader transcript;
    private LlmContextLogRecorder llmContextLogRecorder;
    private SessionLifecycleSource lifecycle;
    private volatile long lastActivityMillis = System.currentTimeMillis();

    EngineSession(String id, Agent agent, InProcessAgentSession session,
                  SessionLock lock, TranscriptRecorder recorder) {
        this.id = id;
        this.agent = agent;
        this.session = session;
        this.lock = lock;
        this.recorder = recorder;
        this.transcript = new TranscriptReader(recorder.store());
    }

    void setLifecycle(SessionLifecycleSource lifecycle) {
        this.lifecycle = lifecycle;
    }

    void setLlmContextLogRecorder(LlmContextLogRecorder llmContextLogRecorder) {
        this.llmContextLogRecorder = llmContextLogRecorder;
    }

    void touch() {
        lastActivityMillis = System.currentTimeMillis();
    }

    /** Epoch millis of the last activity; a session with no snapshot yet is dated by it. */
    long lastActivityAt() {
        return lastActivityMillis;
    }

    boolean idle(long cutoff) {
        return lastActivityMillis < cutoff && !running() && !session.hasPendingWork();
    }

    public String id() {
        return id;
    }

    public Agent agent() {
        return agent;
    }

    public InProcessAgentSession inProcess() {
        return session;
    }

    SessionLifecycleSource lifecycle() {
        return lifecycle;
    }

    public boolean running() {
        return session.isTurnRunning();
    }

    /** Epoch millis when the running turn started; meaningless while the session is idle. */
    long turnStartedAt() {
        return session.turnStartedAtMillis();
    }

    /** A session with no work in flight and no user message is an empty shell the listing must skip. */
    boolean started() {
        if (running() || session.hasPendingWork()) return true;
        try {
            for (var message : List.copyOf(agent.getHistory())) {
                if (message.role == RoleType.USER) return true;
            }
            for (var message : List.copyOf(agent.getMessages())) {
                if (message.role == RoleType.USER) return true;
            }
        } catch (ConcurrentModificationException e) {
            return true;
        }
        return false;
    }

    @SuppressWarnings("PMD.UseTryWithResources")
    public void close() {
        try {
            session.close();
        } finally {
            if (lifecycle != null) lifecycle.close();
            if (llmContextLogRecorder != null) llmContextLogRecorder.close();
            TurnPersistence.clear(id);
            if (lock != null) lock.close();
        }
    }

    /** Persist before closing so a graceful engine shutdown never loses the last turn. */
    public boolean save() {
        touch();
        return TurnPersistence.save(agent, id, LOGGER, "engine session save");
    }

    public ObjectNode stats() {
        var usage = agent.getCurrentTokenUsage();
        var node = JsonUtil.OBJECT_MAPPER.createObjectNode();
        node.put("turns", transcript.totalTurns());
        node.put("inputTokens", usage.getPromptTokens());
        node.put("outputTokens", usage.getCompletionTokens());
        node.put("totalTokens", usage.getTotalTokens());
        node.put("costUsd", agent.getCurrentCostUsd());
        node.put("tools", agent.getToolCalls().size());
        return node;
    }

    public ObjectNode exportMarkdown() {
        var builder = new StringBuilder(4096);
        builder.append("# Session: ").append(id).append("\n\n");
        for (var message : agent.getHistory()) {
            var text = message.getTextContent();
            if (text != null) {
                builder.append("## ").append(message.role.name()).append("\n\n").append(text).append("\n\n");
            }
        }
        var node = JsonUtil.OBJECT_MAPPER.createObjectNode();
        node.put("content", builder.toString());
        return node;
    }

    public ObjectNode compact() {
        var node = JsonUtil.OBJECT_MAPPER.createObjectNode();
        var messages = agent.getMessages();
        var compression = agent.getCompression();
        if (messages.size() <= 4 || compression == null) {
            node.put("compacted", false);
            node.put("reason", "nothing to compact");
            return node;
        }
        int beforeCount = messages.size();
        int beforeTokens = MessageTokenCounterUtil.count(messages);
        var compressed = compression.forceCompress(messages, id, agent.getExecutionContext().getSandbox());
        if (compressed.equals(messages)) {
            node.put("compacted", false);
            var failure = compression.getLastFailure();
            if (failure != null) {
                node.put("reason", failure);
            }
            return node;
        }
        messages.clear();
        messages.addAll(compressed);
        boolean persisted = TurnPersistence.save(agent, id, LOGGER, "compact");
        node.put("compacted", true);
        node.put("persisted", persisted);
        node.put("beforeCount", beforeCount);
        node.put("afterCount", messages.size());
        node.put("beforeTokens", beforeTokens);
        node.put("afterTokens", MessageTokenCounterUtil.count(messages));
        return node;
    }

    public ObjectNode undo() {
        var node = JsonUtil.OBJECT_MAPPER.createObjectNode();
        var messages = agent.getMessages();
        int index = messages.size() - 1;
        while (index >= 0 && messages.get(index).role != RoleType.USER) {
            index--;
        }
        if (index < 0) {
            node.put("removed", 0);
            return node;
        }
        int removed = messages.size() - index;
        var removedMessages = messages.subList(index, messages.size());
        for (var message : removedMessages) {
            agent.removeHistory(message);
        }
        var removedCopy = llmContextLogRecorder != null ? List.copyOf(removedMessages) : null;
        removedMessages.clear();
        if (removedCopy != null) llmContextLogRecorder.rewindRemovedMessages(removedCopy);
        boolean persisted = TurnPersistence.save(agent, id, LOGGER, "undo");
        rewindTranscript(index);
        node.put("removed", removed);
        node.put("persisted", persisted);
        return node;
    }

    public ObjectNode records(ObjectNode params) {
        var beforeSeq = params.path("beforeSeq").asLong(transcript.maxSeq() + 1);
        var turns = params.path("turns").asInt(30);
        var maxRecords = params.path("maxRecords").asInt(1000);
        var page = transcript.page(beforeSeq, turns, maxRecords);
        var node = JsonUtil.OBJECT_MAPPER.createObjectNode();
        var array = node.putArray("records");
        for (var record : page.records()) {
            array.add(JsonUtil.OBJECT_MAPPER.valueToTree(record.toMap()));
        }
        node.put("total_turns", page.totalTurns());
        node.put("max_seq", page.maxSeq());
        if (page.nextBeforeSeq() != null) node.put("next_before_seq", page.nextBeforeSeq());
        var partial = node.putArray("partialTurns");
        for (var turn : page.partialTurns()) {
            var item = partial.addObject();
            item.put("turnId", turn.turnId());
            item.put("side", turn.side());
        }
        node.put("oversized", page.oversized());
        node.put("source", page.source());
        return node;
    }

    public ObjectNode recordPayload(ObjectNode params) {
        var seq = params.path("seq").asLong();
        var field = params.path("field").asText(null);
        Integer index = params.has("index") ? params.path("index").asInt() : null;
        var payload = transcript.payload(seq, field, index);
        if (payload == null) {
            throw RpcException.business("RECORD_NOT_FOUND", "transcript payload not found", "seq", String.valueOf(seq));
        }
        var node = JsonUtil.OBJECT_MAPPER.createObjectNode();
        if (payload.text() != null) node.put("text", payload.text());
        if (payload.path() != null) node.put("path", payload.path());
        node.put("size", payload.size());
        return node;
    }

    private void rewindTranscript(int lastUserIndex) {
        if (lastUserIndex < 0) return;
        var start = recorder.lastTurnStartMessageCount();
        if (start == null || lastUserIndex < start) return;
        var usage = recorder.rewindLast();
        if (usage == null || usage.isEmpty()) return;
        agent.subtractTokenUsage(usage.toUsage(), usage.costUsd());
    }
}
