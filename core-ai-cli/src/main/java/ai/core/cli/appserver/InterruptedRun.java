package ai.core.cli.appserver;

import ai.core.session.transcript.TranscriptKinds;
import ai.core.session.transcript.TranscriptRecord;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The run an engine stop cut off while somebody still owed it work. The journal is the only judge: as soon
 * as the session registers another run there is nothing left to find, so asking twice is safe.
 *
 * @param executionId    the turn that was executing; null when only background work it waited for is lost
 * @param failedAttempts continuations in a row, this run included, that were cut off without getting anywhere
 * @param crashed        the engine died before it could record an end, so the journal alone cannot rule out a stop
 * @author xander
 */
record InterruptedRun(String taskRunId, long startedAtMs, long interruptedAtMs, String executionId, int failedAttempts,
                      boolean crashed) {
    /** Request id prefix of a run that continues another one; the rest is the id of that run. */
    static final String REQUEST_PREFIX = "continue:";
    static final String SESSION_CLOSED = "session_closed";
    static final String ENGINE_RESTARTED = "engine_restarted";
    private static final long PROGRESS_MILLIS = 2L * 60L * 1000L;

    /** @return null when the session's last executed run ended on its own, was stopped, or was superseded */
    static InterruptedRun find(List<JsonNode> records) {
        var runs = new LinkedHashMap<String, Facts>();
        for (var record : records) {
            var taskRunId = record.path("run").path("taskRunId").asText(null);
            if (taskRunId != null) runs.computeIfAbsent(taskRunId, id -> new Facts(record)).observe(record);
        }
        Facts last = null;
        for (var facts : runs.values()) {
            if (facts.executed) last = facts;
        }
        if (last == null || !last.cutOff()) return null;
        var endedSeq = last.endedSeq;
        if (runs.values().stream().anyMatch(facts -> facts.registeredSeq > endedSeq)) return null;
        return new InterruptedRun(last.taskRunId(), last.startedAtMs(), last.lastSeenAtMs, last.executionId(),
                countFailedAttempts(last, runs), last.crashed());
    }

    private static int countFailedAttempts(Facts last, Map<String, Facts> runs) {
        int attempts = 0;
        var facts = last;
        while (facts != null && facts.requestId().startsWith(REQUEST_PREFIX) && facts.gotNowhere()) {
            attempts++;
            facts = runs.get(facts.requestId().substring(REQUEST_PREFIX.length()));
        }
        return attempts;
    }

    boolean turnCutOff() {
        return executionId != null;
    }

    /**
     * Whether the transcript's newest turn is where this run stopped. The user may have gone on in a terminal,
     * which writes no journal, or taken the turn back. A turn the user stopped right before a crash ended as
     * cancelled there, one that was cut off as interrupted.
     */
    boolean isNewest(List<TranscriptRecord> turn) {
        if (turn.isEmpty()) return false;
        var start = turn.getFirst();
        if (!turnCutOff()) return start.ts >= startedAtMs && start.ts <= interruptedAtMs;
        var ended = turn.stream().anyMatch(record -> TranscriptKinds.TURN_COMPLETE.equals(record.kind)
                && Boolean.TRUE.equals(record.bool(crashed ? "interrupted" : "cancelled")));
        if (!ended) return false;
        // a turn nobody typed (a background task's notification) has no id of its own in the transcript
        if (executionId.startsWith("exec-")) return !TranscriptKinds.SOURCE_USER.equals(start.text("source"));
        var inputs = start.objects("inputs");
        return inputs != null && inputs.stream().anyMatch(input -> executionId.equals(input.get("client_turn_id")));
    }

    /** What the journal says about one run. Records may land out of order, so the newest version wins. */
    private static final class Facts {
        private final long registeredSeq;
        private JsonNode state;
        private JsonNode ended;
        private long endedSeq;
        private long lastSeenAtMs;
        private boolean executed;

        Facts(JsonNode first) {
            registeredSeq = first.path("seq").asLong();
            state = first.path("run");
        }

        void observe(JsonNode record) {
            var run = record.path("run");
            if ("run_ended".equals(record.path("type").asText())) {
                ended = record.path("ended");
                endedSeq = record.path("seq").asLong();
                // a graceful stop is recorded as it happens, a crash only when the session is opened again
                if (SESSION_CLOSED.equals(ended.path("reason").asText())) lastSeenAtMs = record.path("at").asLong();
                return;
            }
            lastSeenAtMs = Math.max(lastSeenAtMs, record.path("at").asLong());
            executed = executed || run.hasNonNull("activeExecutionId") || run.hasNonNull("rootDisposition");
            if (run.path("version").asLong() >= state.path("version").asLong()) state = run;
        }

        String taskRunId() {
            return state.path("taskRunId").asText();
        }

        String requestId() {
            return state.path("requestId").asText("");
        }

        long startedAtMs() {
            return state.path("startedAtMs").asLong();
        }

        String executionId() {
            return state.path("activeExecutionId").asText(null);
        }

        /**
         * The disposition only counts between turns: a new turn of the same run does not reset it, so a
         * run the user stopped once and then talked to again still carries "cancelled" while it works.
         */
        boolean cutOff() {
            if (ended == null || !"interrupted".equals(ended.path("outcome").asText())) return false;
            var reason = ended.path("reason").asText();
            if (!SESSION_CLOSED.equals(reason) && !ENGINE_RESTARTED.equals(reason)) return false;
            if (executionId() != null) return true;
            return "awaiting_async".equals(state.path("state").asText())
                    && "returned".equals(state.path("rootDisposition").asText());
        }

        boolean crashed() {
            return ENGINE_RESTARTED.equals(ended.path("reason").asText());
        }

        boolean gotNowhere() {
            if (ended == null) return false;
            return crashed()
                    || SESSION_CLOSED.equals(ended.path("reason").asText()) && ended.path("durationMs").asLong() < PROGRESS_MILLIS;
        }
    }
}
