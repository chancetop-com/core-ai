package ai.core.cli.appserver;

import ai.core.session.transcript.TranscriptKinds;
import ai.core.session.transcript.TranscriptRecord;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class InterruptedRunTest {
    private static TranscriptRecord turnRecord(String kind, long ts) {
        var record = new TranscriptRecord();
        record.kind = kind;
        record.ts = ts;
        return record;
    }

    private static List<TranscriptRecord> turn(String source, String clientTurnId, boolean cancelled) {
        var input = new HashMap<String, Object>();
        input.put("client_turn_id", clientTurnId);
        return List.of(turnRecord(TranscriptKinds.TURN_START, 1_000).put("source", source).put("inputs", List.of(input)),
                turnRecord(TranscriptKinds.TURN_COMPLETE, 1_500).put("cancelled", cancelled));
    }

    private final List<JsonNode> records = new ArrayList<>();

    private ObjectNode record(String type, String runId, long version) {
        var node = Params.object();
        node.put("seq", records.size() + 1L);
        node.put("at", 1_000L);
        node.put("type", type);
        var run = node.putObject("run");
        run.put("taskRunId", runId);
        run.put("version", version);
        run.put("startedAtMs", 1_000L);
        records.add(node);
        return node;
    }

    private void registered(String runId, String requestId) {
        ((ObjectNode) record("run_registered", runId, 1).path("run")).put("state", "registered").put("requestId", requestId);
    }

    private void state(String runId, long version, String requestId, String state, String execution, String disposition) {
        var run = (ObjectNode) record("run_state", runId, version).path("run");
        run.put("state", state).put("requestId", requestId);
        if (execution != null) run.put("activeExecutionId", execution);
        if (disposition != null) run.put("rootDisposition", disposition);
    }

    private void ended(String runId, String outcome, String reason, long durationMs) {
        record("run_ended", runId, 99).putObject("ended").put("taskRunId", runId).put("outcome", outcome)
                .put("reason", reason).put("durationMs", durationMs);
    }

    private void cutOffRun(String runId, String requestId, String reason, long durationMs) {
        registered(runId, requestId);
        state(runId, 3, requestId, "running", "turn-" + runId, null);
        ended(runId, "interrupted", reason, durationMs);
    }

    @Test
    void findsTheTurnAnEngineStopCutOff() {
        cutOffRun("r1", "request-1", "session_closed", 5_000);
        var run = InterruptedRun.find(records);
        assertNotNull(run);
        assertEquals("r1", run.taskRunId());
        assertTrue(run.turnCutOff());
        assertEquals(0, run.failedAttempts());
    }

    @Test
    void onlyTheTurnThatWasCutOffCounts() {
        var run = new InterruptedRun("r1", 900, 1_200, "turn-1", 0, false);
        assertTrue(run.isNewest(turn("user", "turn-1", true)));
        assertFalse(run.isNewest(turn("user", null, true)), "the user went on in a terminal and stopped that turn");
        assertFalse(run.isNewest(turn("user", "turn-1", false)));
        assertFalse(run.isNewest(List.of()));

        var notification = new InterruptedRun("r1", 900, 1_200, "exec-9", 0, false);
        assertTrue(notification.isNewest(turn("task_note", null, true)));
        assertFalse(notification.isNewest(turn("user", null, true)));

        assertTrue(new InterruptedRun("r1", 900, 1_200, null, 0, false).isNewest(turn("user", "turn-1", false)));
        assertFalse(new InterruptedRun("r1", 500, 800, null, 0, false).isNewest(turn("user", null, false)), "a later turn took over");
        assertFalse(new InterruptedRun("r1", 1_100, 1_200, null, 0, false).isNewest(turn("user", null, false)), "the run's own turn was taken back");
    }

    @Test
    void afterACrashTheTranscriptTellsAStopFromACutOff() {
        cutOffRun("r1", "request-1", "engine_restarted", 5_000);
        var run = InterruptedRun.find(records);
        assertTrue(run.crashed());
        var stopped = turn("user", "turn-r1", true);
        assertFalse(run.isNewest(stopped), "the user stopped it and the engine died before the journal knew");
        stopped.getLast().put("interrupted", Boolean.TRUE);
        assertTrue(run.isNewest(stopped));

        records.clear();
        cutOffRun("r1", "request-1", "session_closed", 5_000);
        assertTrue(InterruptedRun.find(records).isNewest(turn("user", "turn-r1", true)), "older engines never wrote interrupted");
    }

    @Test
    void theNewestVersionWinsWhenRecordsLandOutOfOrder() {
        registered("r1", "request-1");
        state("r1", 3, "request-1", "running", "turn-1", null);
        state("r1", 2, "request-1", "awaiting_async", null, null);
        ended("r1", "interrupted", "engine_restarted", 5_000);
        var run = InterruptedRun.find(records);
        assertNotNull(run);
        assertTrue(run.turnCutOff());
    }

    @Test
    void aStopOnlyCountsUntilTheUserTalksToTheRunAgain() {
        registered("r1", "request-1");
        state("r1", 3, "request-1", "awaiting_async", null, "cancelled");
        ended("r1", "interrupted", "session_closed", 5_000);
        assertNull(InterruptedRun.find(records), "stopped with a background task still pending");

        records.clear();
        registered("r1", "request-1");
        state("r1", 3, "request-1", "awaiting_async", null, "cancelled");
        state("r1", 5, "request-1", "running", "turn-2", "cancelled");
        ended("r1", "interrupted", "session_closed", 5_000);
        assertNotNull(InterruptedRun.find(records), "a new turn was working when the engine stopped");
    }

    @Test
    void aRunWaitingForBackgroundWorkIsUnfinished() {
        registered("r1", "request-1");
        state("r1", 3, "request-1", "awaiting_async", null, "returned");
        ended("r1", "interrupted", "session_closed", 5_000);
        var run = InterruptedRun.find(records);
        assertNotNull(run);
        assertFalse(run.turnCutOff());
    }

    @Test
    void ignoresRunsThatEndedOnTheirOwnOrNeverStarted() {
        registered("r1", "request-1");
        state("r1", 3, "request-1", "running", "turn-1", null);
        ended("r1", "returned", "required_work_settled_and_processing_finished", 5_000);
        registered("ghost", "scheduled-1");
        ended("ghost", "interrupted", "session_closed", 5_000);
        assertNull(InterruptedRun.find(records));

        records.clear();
        registered("r2", "request-2");
        state("r2", 3, "request-2", "running", "turn-2", null);
        ended("r2", "interrupted", "user_cancelled", 5_000);
        assertNull(InterruptedRun.find(records));

        records.clear();
        registered("r3", "request-3");
        state("r3", 3, "request-3", "needs_attention", null, "returned");
        ended("r3", "interrupted", "session_closed", 5_000);
        assertNull(InterruptedRun.find(records), "nobody was working on it");
    }

    @Test
    void aQueuedRunDoesNotHideTheOneThatWasWorking() {
        registered("r1", "request-1");
        state("r1", 3, "request-1", "running", "turn-1", null);
        registered("queued", "request-2");
        ended("r1", "interrupted", "session_closed", 5_000);
        ended("queued", "interrupted", "session_closed", 1_000);
        var run = InterruptedRun.find(records);
        assertNotNull(run);
        assertEquals("r1", run.taskRunId());
    }

    @Test
    void theSessionMovingOnMakesTheRunHistory() {
        cutOffRun("r1", "request-1", "session_closed", 5_000);
        registered("r2", "request-2");
        assertNull(InterruptedRun.find(records));
    }

    @Test
    void countsContinuationsThatGotNowhere() {
        cutOffRun("r1", "request-1", "engine_restarted", 5_000);
        cutOffRun("r2", "continue:r1", "engine_restarted", 600_000);
        cutOffRun("r3", "continue:r2", "session_closed", 3_000);
        assertEquals(2, InterruptedRun.find(records).failedAttempts());

        cutOffRun("r4", "continue:r3", "session_closed", 600_000);
        assertEquals(0, InterruptedRun.find(records).failedAttempts(), "ten minutes of work is progress");
    }
}
