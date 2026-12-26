package ai.core.cli.acp;

import ai.core.agent.Agent;
import ai.core.agent.CancelReason;
import ai.core.agent.MaxTurnsExceededException;
import ai.core.agent.lifecycle.PlanUpdateLifecycle;
import ai.core.api.server.session.AgentEvent;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ErrorEvent;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.StatusChangeEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.cli.upgrade.VersionUtil;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.session.FileSessionPersistence;
import ai.core.session.SessionEventDispatcher;
import ai.core.session.SessionStreamingCallback;
import ai.core.session.SessionTurnUsage;
import ai.core.session.ToolCallDeniedException;
import ai.core.session.TurnPersistence;
import ai.core.session.transcript.CommittedContextLog;
import ai.core.session.transcript.InterruptedTurnRecovery;
import ai.core.session.transcript.LlmContextLogRecorder;
import ai.core.session.transcript.LlmContextLogStore;
import ai.core.session.transcript.LocalSessionForker;
import ai.core.session.transcript.TranscriptInput;
import ai.core.session.transcript.TranscriptKinds;
import ai.core.session.transcript.TranscriptMetadata;
import ai.core.session.transcript.TranscriptRecorder;
import ai.core.session.transcript.TranscriptStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Records an editor session the way the terminal and the desktop record theirs: the transcript, which is
 * what a chat shows, and the context log, which is what the model sees. The editor drives the agent without
 * an {@link ai.core.session.InProcessAgentSession}, so this class also says where a turn begins and ends.
 * A record that cannot be written never stops the prompt.
 *
 * @author xander
 */
final class AcpSessionRecorder {
    private static final Logger LOGGER = LoggerFactory.getLogger(AcpSessionRecorder.class);
    private static final String CLIENT = "acp";
    private static final long TURN_UNWIND_MILLIS = 2_000L;
    private static final long UNWIND_POLL_MILLIS = 20L;

    private static boolean isMaxTurns(Throwable failure) {
        return failure instanceof MaxTurnsExceededException || failure.getCause() instanceof MaxTurnsExceededException;
    }

    private final Path sessionsDir;
    private final String sessionId;
    private final Path workspace;
    private final Agent agent;
    private final StreamingCallback streaming;
    // the editor's prompt thread ends a turn, and so does the thread that closes the session
    private final Object turnLock = new Object();
    private boolean opened;
    private volatile TranscriptRecorder transcript;
    private volatile LlmContextLogRecorder contextLog;
    private SessionTurnUsage.Before usageBefore;
    private long turnStartedAtMs;
    private final AtomicLong waitingMs = new AtomicLong();
    private volatile boolean turnOpen;
    private volatile boolean closing;

    AcpSessionRecorder(Path sessionsDir, String sessionId, Path workspace, Agent agent) {
        this.sessionsDir = sessionsDir;
        this.sessionId = sessionId;
        this.workspace = workspace;
        this.agent = agent;
        this.streaming = new SessionStreamingCallback(sessionId, this::onEvent, agent.getExecutionContext(), waitingMs::addAndGet);
        agent.addLifecycle(new PlanUpdateLifecycle(this::onEvent));
        SessionEventDispatcher.forwardCompression(agent, sessionId, this::onEvent);
    }

    String sessionId() {
        return sessionId;
    }

    /** Takes up the records of a session that was restored into the agent. One without a first prompt has none. */
    void openExisting() {
        if (agent.hasUserMessage() || LlmContextLogStore.exists(sessionsDir, sessionId)) open(true);
    }

    /**
     * Continues another session in this one, which must not have a conversation yet: the editor knows the
     * session by this id and will ask for it again, so the other one is copied and stays as it is.
     *
     * @return false when this session already has records of its own
     */
    boolean continueFrom(String sourceSessionId) {
        if (opened || agent.hasUserMessage()) return false;
        LocalSessionForker.fork(sessionsDir, sourceSessionId, sessionId, null);
        AcpSessionLoader.restore(agent, new FileSessionPersistence(sessionsDir.toString()), sessionId);
        open(true);
        return true;
    }

    /** What the model streams, as events for the transcript. */
    StreamingCallback streaming() {
        return streaming;
    }

    void onEvent(AgentEvent event) {
        writeTranscript("event", recorder -> SessionEventDispatcher.dispatch(recorder, event));
    }

    void approval(String callId, ApprovalDecision decision) {
        writeTranscript("approval", recorder -> recorder.approval(callId, decision));
    }

    void beginTurn(String prompt) {
        open(false);
        synchronized (turnLock) {
            usageBefore = SessionTurnUsage.before(agent);
            turnStartedAtMs = System.currentTimeMillis();
            waitingMs.set(0);
            turnOpen = true;
        }
        writeContextLog("turn start", recorder -> recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING)));
        writeTranscript("turn start", recorder -> recorder.beginTurn(List.of(new TranscriptInput(prompt, List.of(), null)),
                TranscriptKinds.SOURCE_USER, model(), null));
    }

    void completeTurn(String output) {
        synchronized (turnLock) {
            if (!turnOpen) return;
            if (agent.isCancelled()) {
                endTurn(SessionTurnUsage.cancelled(agent, sessionId, output, usageBefore));
            } else {
                endTurn(finished(output));
            }
        }
    }

    /** Ends the turn an exception left. Not every one is a failure: a stop and the turn limit end up here too. */
    void failTurn(Throwable failure) {
        synchronized (turnLock) {
            if (!turnOpen) return;
            if (isMaxTurns(failure)) {
                var event = finished(agent.getOutput());
                event.maxTurnsReached = Boolean.TRUE;
                endTurn(event);
            } else if (agent.isCancelled() || failure instanceof ToolCallDeniedException) {
                endTurn(SessionTurnUsage.cancelled(agent, sessionId, "", usageBefore));
            } else {
                var error = ErrorEvent.of(sessionId, failure.getMessage(), "");
                writeTranscript("failed turn", recorder -> recorder.failTurn(error, SessionTurnUsage.of(agent, usageBefore)));
                writeContextLog("failed turn", recorder -> recorder.onError(error));
                turnOpen = false;
            }
        }
    }

    /**
     * @param removed the messages that were taken out of the agent, starting with what the user asked
     * @param index   where the first of them stood
     */
    void undone(List<Message> removed, int index) {
        var finished = new AtomicBoolean();
        writeContextLog("undo", recorder -> finished.set(recorder.rewindRemovedMessages(removed)));
        writeTranscript("undo", recorder -> {
            var usage = recorder.rewindAsked(removed.getFirst().getTextContent(), index, finished.get());
            if (usage != null && !usage.isEmpty()) agent.subtractTokenUsage(usage.toUsage(), usage.costUsd());
        });
        writeContextLog("undo", LlmContextLogRecorder::vouchForTranscript);
    }

    /** The editor is gone, but nobody asked for the work to stop: lets the running turn end as cut off, not as stopped. */
    void interruptForClose() {
        closing = true;
        if (!turnOpen) return;
        var token = agent.getExecutionContext().getCancellationToken();
        if (token != null) token.cancel(CancelReason.SESSION_CLOSED);
        var deadline = System.currentTimeMillis() + TURN_UNWIND_MILLIS;
        try {
            while (turnOpen && System.currentTimeMillis() < deadline) Thread.sleep(UNWIND_POLL_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    void close() {
        closing = true;
        synchronized (turnLock) {
            if (turnOpen) endTurn(SessionTurnUsage.cancelled(agent, sessionId, "", usageBefore));
        }
        writeTranscript("close", TranscriptRecorder::close);
        writeContextLog("close", LlmContextLogRecorder::close);
    }

    private void open(boolean load) {
        if (opened) return;
        opened = true;
        var recovered = load && InterruptedTurnRecovery.recover(sessionsDir, sessionId, agent);
        quietly("transcript", "open", () -> openTranscript(load));
        quietly("context log", "open", () -> contextLog = LlmContextLogRecorder.attachToAgent(sessionsDir, sessionId, agent, transcript, load));
        if (recovered) TurnPersistence.save(agent, sessionId, LOGGER, "recovery");
    }

    private void openTranscript(boolean load) {
        var metadata = new TranscriptMetadata(workspace.toString(), VersionUtil.getCurrentVersion(), CLIENT, this::model, null);
        var recorder = new TranscriptRecorder(TranscriptStore.open(sessionsDir, sessionId), metadata, this::messageCount, null);
        // in a new session there can only be the note about a stop that came before the first prompt
        var earlier = load ? agent.getMessages() : List.<Message>of();
        var seed = recorder.sessionStart(earlier, load ? CommittedContextLog.read(sessionsDir, sessionId) : CommittedContextLog.NONE);
        agent.seedTokenUsage(seed.toUsage(), seed.costUsd());
        transcript = recorder;
    }

    /** An editor rarely picks a model, and then the agent only knows that it uses the provider's default. */
    private String model() {
        if (agent.getModel() != null) return agent.getModel();
        var config = agent.getLLMProvider().config;
        return config == null ? null : config.getModel();
    }

    /** A new or copied session gets its system message with its first turn, and every later position counts it. */
    private int messageCount() {
        var messages = agent.getMessages();
        return messages.isEmpty() || messages.getFirst().role == RoleType.SYSTEM ? messages.size() : messages.size() + 1;
    }

    private TurnCompleteEvent finished(String output) {
        var event = TurnCompleteEvent.of(sessionId, output == null ? "" : output);
        SessionTurnUsage.populate(agent, event, usageBefore);
        return event;
    }

    private boolean isStoppedByUser() {
        var token = agent.getExecutionContext().getCancellationToken();
        return token != null && token.getReason() == CancelReason.USER_CANCELLED;
    }

    /** The context log looks up where the turn ends in the transcript, so the transcript comes first. */
    private void endTurn(TurnCompleteEvent event) {
        event.durationMs = System.currentTimeMillis() - turnStartedAtMs;
        if (waitingMs.get() > 0) event.waitingMs = waitingMs.get();
        if (closing && Boolean.TRUE.equals(event.cancelled) && !isStoppedByUser()) event.interrupted = Boolean.TRUE;
        writeTranscript("turn end", recorder -> recorder.completeTurn(event));
        writeContextLog("turn end", recorder -> recorder.onTurnComplete(event));
        turnOpen = false;
    }

    private void writeTranscript(String what, Consumer<TranscriptRecorder> write) {
        var recorder = transcript;
        if (recorder != null) quietly("transcript", what, () -> write.accept(recorder));
    }

    private void writeContextLog(String what, Consumer<LlmContextLogRecorder> write) {
        var recorder = contextLog;
        if (recorder != null) quietly("context log", what, () -> write.accept(recorder));
    }

    private void quietly(String where, String what, Runnable write) {
        try {
            write.run();
        } catch (RuntimeException e) {
            LOGGER.warn("failed to write {} of the {}, sessionId={}", what, where, sessionId, e);
        }
    }
}
