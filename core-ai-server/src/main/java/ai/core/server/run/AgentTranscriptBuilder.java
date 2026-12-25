package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.guard.RunHarnessState;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.domain.TranscriptEntry;
import ai.core.server.evaluation.service.EvalMockToolProvider;
import ai.core.utils.JsonUtil;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * Converts agent message history into persisted transcript entries including tool calls and results.
 *
 * @author stephen
 */
public final class AgentTranscriptBuilder {
    private static final int MAX_TRANSCRIPT_RESULT_LENGTH = 10240;

    public static List<TranscriptEntry> fromAgent(Agent agent) {
        var transcript = new ArrayList<TranscriptEntry>();
        var context = agent.getExecutionContext();
        for (var message : agent.getMessages()) {
            appendMessage(transcript, message, context);
        }
        appendGraderEvents(transcript, context);
        return transcript;
    }

    public static List<TranscriptEntry> fromPausedAgent(Agent agent, String approvalId, ZonedDateTime waitExpiresAt) {
        var transcript = fromAgent(agent);
        var pause = agent.getExecutionContext() != null ? agent.getExecutionContext().getPauseState() : null;
        if (pause != null && pause.getPendingApproval() != null) {
            var pending = pause.getPendingApproval();
            var entry = new TranscriptEntry();
            entry.timestamp = ZonedDateTime.now();
            entry.role = "tool";
            entry.name = pending.toolName();
            entry.args = pending.canonicalArgsJson();
            entry.status = "WAIT_USER_APPROVAL";
            entry.result = "approvalId=" + approvalId + ", waitExpiresAt=" + (waitExpiresAt == null ? "never" : waitExpiresAt);
            entry.content = entry.result;
            transcript.add(entry);
        }
        return transcript;
    }

    private static void appendGraderEvents(List<TranscriptEntry> transcript, ExecutionContext context) {
        var state = RunHarnessState.of(context);
        if (state == null) return;
        for (var event : state.outcomeGuardEvents()) {
            var entry = new TranscriptEntry();
            entry.timestamp = event.timestamp() != null ? event.timestamp() : ZonedDateTime.now();
            entry.role = "grader";
            entry.name = "outcome_rubric_guard (iter " + event.iteration() + ")";
            entry.status = event.status().name();
            var details = new LinkedHashMap<String, Object>();
            details.put("status", event.status().name());
            details.put("iteration", event.iteration());
            if (event.graderMode() != null) details.put("grader_mode", event.graderMode().name());
            details.put("llm_fallback_triggered", event.llmFallbackTriggered());
            if (event.schemaValid() != null) details.put("schema_valid", event.schemaValid());
            details.put("evidence_truncated", event.evidenceTruncated());
            details.put("duration_ms", event.durationMs());
            if (!event.probeScores().isEmpty()) details.put("probe_scores", event.probeScores());
            if (!event.failedCriteria().isEmpty()) details.put("failed_criteria", event.failedCriteria());
            if (event.graderDegraded()) details.put("grader_degraded", Boolean.TRUE);
            if (event.errorMessage() != null && !event.errorMessage().isBlank()) details.put("error_message", event.errorMessage());
            entry.result = truncate(JsonUtil.toJson(details));
            if (event.feedbackMessage() != null && !event.feedbackMessage().isBlank()) {
                entry.content = truncate(event.feedbackMessage());
            } else {
                var mode = event.graderMode() == null ? "DEFAULT" : event.graderMode().name();
                entry.content = event.status().name() + " (" + mode
                    + (event.llmFallbackTriggered() ? ", llm_fallback=true" : "")
                    + ", " + event.durationMs() + "ms)";
            }
            transcript.add(entry);
        }
    }

    private static void appendMessage(List<TranscriptEntry> transcript, Message message, ExecutionContext context) {
        var content = extractContent(message);
        if (message.role == RoleType.ASSISTANT && message.toolCalls != null && !message.toolCalls.isEmpty()) {
            appendAssistantToolCalls(transcript, content, message.toolCalls);
            return;
        }
        if (message.role == RoleType.TOOL) {
            var entry = new TranscriptEntry();
            entry.timestamp = ZonedDateTime.now();
            entry.role = "tool";
            entry.name = message.name;
            entry.result = content;
            entry.content = content;
            var mockStatus = EvalMockToolProvider.consumeInvocationStatus(context, message.name);
            entry.status = mockStatus != null ? mockStatus : "COMPLETED";
            transcript.add(entry);
            return;
        }
        var entry = new TranscriptEntry();
        entry.timestamp = ZonedDateTime.now();
        entry.role = message.role != null ? message.role.name().toLowerCase(Locale.ROOT) : "unknown";
        entry.content = content;
        transcript.add(entry);
    }

    private static void appendAssistantToolCalls(List<TranscriptEntry> transcript, String content, List<FunctionCall> toolCalls) {
        if (content != null && !content.isBlank()) {
            var assistant = new TranscriptEntry();
            assistant.timestamp = ZonedDateTime.now();
            assistant.role = "assistant";
            assistant.content = content;
            transcript.add(assistant);
        }
        for (var call : toolCalls) {
            var entry = new TranscriptEntry();
            entry.timestamp = ZonedDateTime.now();
            entry.role = "tool_call";
            entry.name = call.function != null ? call.function.name : null;
            entry.args = truncate(call.function != null ? call.function.arguments : null);
            entry.status = "CALL";
            transcript.add(entry);
        }
    }

    private static String extractContent(Message message) {
        var content = message.getJoinedTextContent();
        if (content == null && message.content != null && !message.content.isEmpty()) {
            content = message.content.getFirst().text;
        }
        return truncate(content);
    }

    private static String truncate(String value) {
        if (value == null || value.length() <= MAX_TRANSCRIPT_RESULT_LENGTH) return value;
        return value.substring(0, MAX_TRANSCRIPT_RESULT_LENGTH) + "...(truncated)";
    }

    private AgentTranscriptBuilder() {
    }
}
