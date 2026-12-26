package ai.core.cli.appserver;

import ai.core.session.SessionCommandQueue;
import ai.core.session.transcript.TranscriptRecord;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * {@code session/continue}: starts a new run that carries on with the one an engine stop cut off. The old
 * run stays ended as interrupted and none of its tool calls is replayed. The client may ask as often as it
 * likes: a session that is working, was stopped by the user or has moved on is skipped.
 *
 * @author xander
 */
final class SessionContinueApi {
    static final String CAPABILITY = "session_continue_v1";
    /** Continuations in a row that got nowhere before only the user may ask again; the task may be what kills the engine. */
    private static final int MAX_FAILED_ATTEMPTS = 3;

    private static ObjectNode skipped(EngineSession session, String reason) {
        var node = Params.object();
        node.put("sessionId", session.id());
        node.put("status", "skipped");
        node.put("reason", reason);
        return node;
    }

    private final EngineBootstrap bootstrap;
    private final EngineSessionRegistry registry;

    SessionContinueApi(EngineBootstrap bootstrap, EngineSessionRegistry registry) {
        this.bootstrap = bootstrap;
        this.registry = registry;
    }

    /**
     * Params: {@code sessionId}, optional {@code taskRunId} (the run the client saw cut off) and optional
     * {@code manual} (the user asked, so the attempt limit does not apply).
     */
    ObjectNode continueRun(ObjectNode params) {
        bootstrap.requireTrusted("continuing a session");
        registry.intake.requireIdle("continuing a session");
        var session = registry.requireSession(params);
        if (session.inProcess().hasPendingWork()) return skipped(session, "running");
        var run = session.interruptedRun();
        var expected = Params.optionalText(params, "taskRunId");
        if (run == null || expected != null && !expected.equals(run.taskRunId())) return skipped(session, "superseded");
        if (run.failedAttempts() >= MAX_FAILED_ATTEMPTS && !params.path("manual").asBoolean(false)) {
            return skipped(session, "attempt_limit");
        }
        return start(session, run, session.lastTurn());
    }

    private ObjectNode start(EngineSession session, InterruptedRun run, List<TranscriptRecord> turn) {
        var turnId = "continue-" + UUID.randomUUID();
        var messages = new ArrayList<SessionCommandQueue.QueuedMessage>();
        messages.add(new SessionCommandQueue.QueuedMessage(
                ContinuationPrompt.of(run, turn, session.visibleRecords(), session.agent().getMessages()), null, null, turnId));
        var unread = session.undeliveredInput(turn);
        if (unread != null) {
            messages.add(new SessionCommandQueue.QueuedMessage(unread.text(), null,
                    unread.attachments().isEmpty() ? null : unread.attachments(), turnId + "-unread"));
        }
        // registering the new run is what makes a second request a no-op, so it comes before the work starts
        var requestId = InterruptedRun.REQUEST_PREFIX + run.taskRunId();
        var taskRuns = session.inProcess().taskRuns();
        var opened = taskRuns.openRoot(requestId, turnId);
        session.inProcess().enqueueTogether(messages);
        taskRuns.requestQueued(requestId, turnId);
        var node = Params.object();
        node.put("sessionId", session.id());
        node.put("status", "continued");
        node.put("interruptedRunId", run.taskRunId());
        node.putObject("taskRun").put("taskRunId", opened.taskRunId()).put("runGeneration", opened.runGeneration());
        return node;
    }
}
