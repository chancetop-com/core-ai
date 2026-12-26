package ai.core.cli.appserver;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.transcript.TranscriptKinds;
import ai.core.session.transcript.TranscriptRecord;
import ai.core.tool.tools.TaskTool;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Tells the model that the engine went away under its unfinished work. The conversation it still sees ends
 * at its last finished step, so the prompt names what is missing from there: the tool calls of the step that
 * was cut off and the background tasks that died. Tool output is never quoted, it is not ours to vouch for.
 *
 * @author xander
 */
final class ContinuationPrompt {
    /** Clients recognize the notice by this line; keep it in step with the desktop's parseContinuationNotice. */
    static final String MARKER = "[Continued after restart]";
    private static final int MAX_CALLS = 12;
    private static final int MAX_ARGUMENTS = 400;
    private static final int MAX_REQUEST = 8_000;
    private static final int MIN_MATCH = 200;
    private static final String FINISHED = "finished, but its result was not delivered to you";
    private static final String STOPPED = "stopped";
    private static final String KILLED = "stopped before it finished; processes it had started may still be running";
    // the process of a shell command outlives the engine, and nothing recorded what became of it
    private static final String UNTRACKED = "outcome unknown: the command may still be running or may have finished since, and its output was not kept";

    /**
     * @param turn       every transcript record of the turn that was cut off
     * @param transcript every turn that was not taken back; background tasks may have been launched by an earlier turn of the run
     * @param context    the messages the model will see
     */
    static String of(InterruptedRun run, List<TranscriptRecord> turn, List<TranscriptRecord> transcript, List<Message> context) {
        var text = new StringBuilder(1024);
        text.append(MARKER).append('\n').append(run.turnCutOff()
                ? "core-ai was closed or restarted while you were working on the task above, and it is running again now."
                : "core-ai was closed or restarted while background tasks you were waiting for were still running, and it is running again now.")
                .append(" Nobody asked you to stop. Carry on with the unfinished work right away: take the next concrete step in this"
                + " turn. Do not answer with only a summary, do not ask whether to go on, and do not repeat steps that are"
                + " already done. If the task turns out to be finished already, say so and give the result.\n");
        appendMissingRequest(text, turn, context);
        if (run.turnCutOff()) appendLostCalls(text, turn, context);
        appendUnreportedTasks(text, transcript, run.startedAtMs());
        return "<system-reminder>\n" + text.toString().strip().replace("</system-reminder>", "") + "\n</system-reminder>";
    }

    /** A session written by an older engine may have lost the cut-off request itself. */
    private static void appendMissingRequest(StringBuilder text, List<TranscriptRecord> turn, List<Message> context) {
        if (turn.isEmpty()) return;
        var inputs = turn.getFirst().objects("inputs");
        if (inputs == null) return;
        for (var input : inputs) {
            var request = string(input.get("text"));
            if (request == null) request = string(input.get("text_preview"));
            if (request == null || request.isBlank() || request.contains(MARKER) || holds(context, request)) continue;
            text.append("\nThe request you were working on, which your conversation no longer shows:\n")
                    .append(truncate(request.strip(), MAX_REQUEST)).append('\n');
        }
    }

    private static boolean holds(List<Message> context, String request) {
        var stripped = request.strip();
        var wanted = stripped.substring(0, Math.min(stripped.length(), MIN_MATCH));
        for (var message : context) {
            if (message.role != RoleType.USER) continue;
            var content = message.getJoinedTextContent();
            if (content != null && content.contains(wanted)) return true;
        }
        return false;
    }

    private static void appendLostCalls(StringBuilder text, List<TranscriptRecord> turn, List<Message> context) {
        var lost = lostCalls(turn, context);
        if (lost.isEmpty()) return;
        text.append("\nTool calls you had already made in the step that was cut off; their output never reached you:\n");
        if (lost.size() > MAX_CALLS) text.append("- ").append(lost.size() - MAX_CALLS).append(" earlier ones\n");
        for (var call : lost.subList(Math.max(0, lost.size() - MAX_CALLS), lost.size())) {
            // some providers number calls per conversation, so a subagent's call can carry the same id
            var records = turn.stream().filter(record -> call.text("callId").equals(record.text("callId")) && record.text("parentCallId") == null
                    && (record.text("taskId") == null || !TranscriptKinds.TOOL_APPROVAL.equals(record.kind))).toList();
            text.append("- ").append(call.text("toolName")).append(' ').append(arguments(call)).append(" -> ")
                    .append(outcome(records)).append('\n');
        }
        text.append("Check the current state before you make any of these calls again. A shell command may have left files half"
                + " written, and processes it started may still be running.\n");
    }

    /** Calls after the last step the model still sees. Older ones it has seen, even where a summary replaced them. */
    private static List<TranscriptRecord> lostCalls(List<TranscriptRecord> turn, List<Message> context) {
        var known = new HashSet<String>();
        for (var message : context) {
            if (message.toolCalls != null) message.toolCalls.forEach(call -> known.add(call.id));
        }
        var lost = new ArrayList<TranscriptRecord>();
        for (var record : turn) {
            var callId = record.text("callId");
            if (TranscriptKinds.COMPRESSION.equals(record.kind)) {
                // one that never finished replaced nothing
                if (Boolean.TRUE.equals(record.bool("completed"))) lost.clear();
            } else if (callId != null) {
                if (known.contains(callId)) lost.clear();
                // a subagent's own calls are part of the call that launched it
                else if (TranscriptKinds.TOOL_START.equals(record.kind) && record.text("parentCallId") == null) lost.add(record);
            }
        }
        return lost;
    }

    private static String outcome(List<TranscriptRecord> records) {
        var approvals = records.stream().filter(record -> TranscriptKinds.TOOL_APPROVAL.equals(record.kind))
                .dropWhile(record -> record.text("decision") != null).toList();
        var decision = approvals.stream().map(record -> record.text("decision")).filter(Objects::nonNull).findFirst().orElse(null);
        if (decision != null && decision.startsWith("DENY")) return "never ran: the user refused it";
        if (decision == null && !approvals.isEmpty()) return "never ran: it was still waiting for the user's approval";
        var status = records.stream().filter(record -> TranscriptKinds.TOOL_RESULT.equals(record.kind)).findFirst()
                .map(record -> record.text("status")).orElse(null);
        if (status == null) return "outcome unknown: it may have run fully, partly or not at all";
        if ("success".equals(status)) return "finished successfully";
        return "ended with status " + status + ", it may have run partly";
    }

    private static String arguments(TranscriptRecord call) {
        var arguments = call.text("arguments");
        if (arguments == null) arguments = call.text("arguments_preview");
        return arguments == null ? "{}" : truncate(arguments.replaceAll("\\s+", " "), MAX_ARGUMENTS);
    }

    /**
     * The model was promised a notification for each of these. The status alone does not tell whether it came: a
     * task that finished during the turn was still waiting its turn. A subagent ends with the engine, a shell
     * command does not.
     */
    private static void appendUnreportedTasks(StringBuilder text, List<TranscriptRecord> transcript, long runStartedAtMs) {
        Map<String, String> unreported = new LinkedHashMap<>();
        for (var record : transcript) {
            if (record.ts < runStartedAtMs) continue;
            if (TranscriptKinds.TURN_START.equals(record.kind)) unreported.keySet().removeIf(taskId -> notifies(record, taskId));
            var taskId = record.text("taskId");
            var status = record.text("status");
            if (taskId == null || status == null) continue;
            if (TranscriptKinds.TOOL_RESULT.equals(record.kind)) {
                if ("async_launched".equals(status)) unreported.put(taskId, TaskTool.TOOL_NAME.equals(record.text("toolName")) ? STOPPED : UNTRACKED);
                else if (FINISHED.equals(unreported.get(taskId))) unreported.remove(taskId);
            } else if (TranscriptKinds.TASK_STATUS.equals(record.kind)) {
                if ("cancelled".equals(status)) unreported.replace(taskId, UNTRACKED, KILLED);
                else if ("completed".equals(status) || "failed".equals(status)) unreported.replace(taskId, FINISHED);
            }
        }
        if (unreported.isEmpty()) return;
        text.append("\nBackground tasks you started; core-ai no longer tracks them and will not notify you about them:\n");
        unreported.forEach((taskId, state) -> text.append("- ").append(taskId).append(": ").append(state).append('\n'));
        text.append("Check what they left behind, and whether a command is still running, before you start any of them again."
                + " Start again only what you still need.\n");
    }

    private static boolean notifies(TranscriptRecord turnStart, String taskId) {
        var inputs = turnStart.objects("inputs");
        if (inputs == null || TranscriptKinds.SOURCE_USER.equals(turnStart.text("source"))) return false;
        return inputs.stream().anyMatch(input -> String.valueOf(input.get("text")).contains(taskId));
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max) + "...";
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private ContinuationPrompt() {
    }
}
