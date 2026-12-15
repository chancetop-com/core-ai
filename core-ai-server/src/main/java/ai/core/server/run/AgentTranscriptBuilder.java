package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.domain.TranscriptEntry;
import ai.core.server.evaluation.service.EvalMockToolProvider;

import java.time.ZonedDateTime;
import java.util.ArrayList;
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
        return transcript;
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
