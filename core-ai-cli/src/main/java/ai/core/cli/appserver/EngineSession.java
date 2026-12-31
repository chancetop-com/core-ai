package ai.core.cli.appserver;

import ai.core.agent.Agent;
import ai.core.agent.LiveMessages;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.cli.antigravity.AntigravityAgent;
import ai.core.llm.domain.RoleType;
import ai.core.session.InProcessAgentSession;
import ai.core.session.SessionLock;
import ai.core.session.TurnPersistence;
import ai.core.session.transcript.LlmContextLogRecorder;
import ai.core.session.transcript.TranscriptReader;
import ai.core.session.transcript.TranscriptRecord;
import ai.core.session.transcript.TranscriptRecorder;
import ai.core.utils.JsonUtil;
import ai.core.utils.MessageTokenCounterUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Locale;

/**
 * One live engine session: the agent, its {@link InProcessAgentSession} and the headless equivalents
 * of the REPL control-plane commands (stats / export / compact / undo).
 *
 * @author stephen
 */
public class EngineSession {
    private static final Logger LOGGER = LoggerFactory.getLogger(EngineSession.class);
    private static final int DEFAULT_HISTORY_LIMIT = 100;
    private static final int MAX_HISTORY_LIMIT = 500;

    static RpcException notInAntigravity(String action) {
        return RpcException.business("NOT_IN_ANTIGRAVITY", action + " is not available in a chat that runs in Antigravity");
    }

    private final String id;
    private final Agent agent;
    private final InProcessAgentSession session;
    private final SessionLock lock;
    private final TranscriptRecorder recorder;
    private final TranscriptReader transcript;
    private final PendingApproval approval;
    private LlmContextLogRecorder llmContextLogRecorder;
    private SessionLifecycleSource lifecycle;
    private AntigravityAgent ownAgent;
    private volatile long lastActivityMillis = System.currentTimeMillis();

    EngineSession(String id, Agent agent, InProcessAgentSession session,
                  SessionLock lock, TranscriptRecorder recorder) {
        this(id, agent, session, lock, recorder, PendingApproval.attach(session));
    }

    EngineSession(String id, Agent agent, InProcessAgentSession session,
                  SessionLock lock, TranscriptRecorder recorder, PendingApproval approval) {
        this.id = id;
        this.agent = agent;
        this.session = session;
        this.lock = lock;
        this.recorder = recorder;
        this.transcript = new TranscriptReader(recorder.store());
        this.approval = approval;
    }

    void setLifecycle(SessionLifecycleSource lifecycle) {
        this.lifecycle = lifecycle;
    }

    void setLlmContextLogRecorder(LlmContextLogRecorder llmContextLogRecorder) {
        this.llmContextLogRecorder = llmContextLogRecorder;
    }

    void setOwnAgent(AntigravityAgent ownAgent) {
        this.ownAgent = ownAgent;
    }

    /** Whether Antigravity does the work and keeps the history the model sees. */
    boolean runsOwnAgent() {
        return ownAgent != null;
    }

    private void requireCoreAiAgent(String action) {
        if (runsOwnAgent()) throw notInAntigravity(action);
    }

    /** The other agent reads the chat from disk, and whatever still runs would end with this one. */
    void prepareAgentChange() {
        if (session.hasPendingWork()) {
            throw RpcException.business("SESSION_BUSY", "This chat still has work running. Switch the model when it has finished.");
        }
        if (!save()) {
            throw RpcException.business("SAVE_FAILED", "The chat could not be saved, so it stays with its model. Check the free disk space and try again.");
        }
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

    /** The run an engine stop cut off, as long as its turn is still the newest one: terminals keep no journal. */
    InterruptedRun interruptedRun() {
        var run = lifecycle == null ? null : lifecycle.interruptedRun();
        return run != null && run.isNewest(lastTurn()) ? run : null;
    }

    List<TranscriptRecord> lastTurn() {
        return transcript.lastTurn();
    }

    List<TranscriptRecord> visibleRecords() {
        return transcript.visibleRecords();
    }

    SendParts.Parsed undeliveredInput(List<TranscriptRecord> turn) {
        return UndeliveredInputs.of(turn, recorder.store());
    }

    /** What a client needs to show this session right after opening it, whoever started its turn. */
    ObjectNode openState() {
        var node = JsonUtil.OBJECT_MAPPER.createObjectNode();
        node.put("sessionId", id);
        node.put("status", running() ? "running" : "idle");
        node.put("messageCount", agent.getHistory().size());
        approval.describe(node);
        var interrupted = session.hasPendingWork() ? null : interruptedRun();
        if (interrupted != null) {
            var cut = node.putObject("interruptedRun");
            cut.put("taskRunId", interrupted.taskRunId());
            cut.put("interruptedAtMs", interrupted.interruptedAtMs());
        }
        return node;
    }

    void approve(String callId, ApprovalDecision decision, String approvalId) {
        session.approveToolCall(callId, decision, approvalId);
    }

    ObjectNode history(ObjectNode params) {
        int limit = Math.max(1, Math.min(Params.intParam(params, "limit", DEFAULT_HISTORY_LIMIT), MAX_HISTORY_LIMIT));
        var history = agent.getHistory();
        int total = history.size();
        var cursor = Params.optionalInt(params, "cursor");
        int end = cursor == null ? total : Math.max(0, Math.min(cursor, total));
        int begin = Math.max(0, end - limit);
        var node = JsonUtil.OBJECT_MAPPER.createObjectNode();
        var array = node.putArray("messages");
        for (var message : history.subList(begin, end)) {
            var text = message.getTextContent();
            if (text == null || text.isBlank()) continue;
            var item = array.addObject();
            item.put("role", message.role.name().toLowerCase(Locale.ROOT));
            item.put("text", text);
        }
        node.put("total", total);
        if (begin > 0) node.put("nextCursor", String.valueOf(begin));
        return node;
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
            if (ownAgent != null) ownAgent.close();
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
        requireCoreAiAgent("Compacting");
        var node = JsonUtil.OBJECT_MAPPER.createObjectNode();
        var messages = LiveMessages.snapshot(agent.getMessages());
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
        LiveMessages.replaceFirst(agent.getMessages(), beforeCount, compressed);
        boolean persisted = TurnPersistence.save(agent, id, LOGGER, "compact");
        node.put("compacted", true);
        node.put("persisted", persisted);
        node.put("beforeCount", beforeCount);
        node.put("afterCount", agent.getMessages().size());
        node.put("beforeTokens", beforeTokens);
        node.put("afterTokens", MessageTokenCounterUtil.count(agent.getMessages()));
        return node;
    }

    public ObjectNode undo() {
        requireCoreAiAgent("Undo");
        var node = JsonUtil.OBJECT_MAPPER.createObjectNode();
        var messages = agent.getMessages();
        int index = LiveMessages.lastQuestion(messages);
        if (index < 0) {
            node.put("removed", 0);
            return node;
        }
        int removed = messages.size() - index;
        var asked = messages.get(index).getTextContent();
        var removedMessages = messages.subList(index, messages.size());
        for (var message : removedMessages) {
            agent.removeHistory(message);
        }
        var removedCopy = llmContextLogRecorder != null ? List.copyOf(removedMessages) : null;
        removedMessages.clear();
        var finished = removedCopy != null && llmContextLogRecorder.rewindRemovedMessages(removedCopy);
        boolean persisted = TurnPersistence.save(agent, id, LOGGER, "undo");
        rewindTranscript(index, asked, finished);
        if (llmContextLogRecorder != null) llmContextLogRecorder.vouchForTranscript();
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

    private void rewindTranscript(int lastUserIndex, String asked, boolean finished) {
        var usage = recorder.rewindAsked(asked, lastUserIndex, finished);
        if (usage == null || usage.isEmpty()) return;
        agent.subtractTokenUsage(usage.toUsage(), usage.costUsd());
    }
}
