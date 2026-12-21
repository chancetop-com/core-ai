package ai.core.telemetry;

import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.Content;
import ai.core.utils.JsonUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Builds the request payload recorded on the LLM span. A trace is a diagnostic side channel: it must
 * never become a second copy of the request. Oversized data URIs are replaced before serialization
 * (so the giant JSON is never allocated), oversized text is truncated, and an input over the byte cap
 * falls back to a structured summary and finally to a single bounded string.
 */
final class LLMTraceInput {
    private static final int MAX_SPAN_INPUT_BYTES = 256 * 1024;
    private static final int MAX_INLINE_TRACE_IMAGE_BYTES = 32 * 1024;
    private static final int MAX_TRACE_TEXT_CHARS = 32 * 1024;
    private static final int SUMMARY_TEXT_CHARS = 2 * 1024;
    private static final int COMPACT_SUMMARY_CHARS = 32 * 1024;

    static TraceInput build(CompletionRequest request) {
        try {
            var messages = traceMessages(request.messages);
            var json = serializeInput(request, messages);
            var bytes = utf8Length(json);
            if (bytes <= MAX_SPAN_INPUT_BYTES) return new TraceInput(json, false, bytes);
            var summary = serializeSummary(request, messages);
            var summaryBytes = utf8Length(summary);
            if (summaryBytes <= MAX_SPAN_INPUT_BYTES) return new TraceInput(summary, true, summaryBytes);
            var compact = compactSummary(messages);
            return new TraceInput(compact, true, utf8Length(compact));
        } catch (RuntimeException e) {
            var compact = compactSummary(request.messages);
            return new TraceInput(compact, true, utf8Length(compact));
        }
    }

    private static String serializeInput(CompletionRequest request, List<ai.core.llm.domain.Message> messages) {
        var input = new LinkedHashMap<String, Object>();
        if (messages != null && !messages.isEmpty()) {
            input.put("messages", messages);
        }
        if (request.tools != null && !request.tools.isEmpty()) {
            input.put("tools", request.tools);
        }
        if (request.toolChoice != null) {
            input.put("tool_choice", request.toolChoice);
        }
        return JsonUtil.toJson(input);
    }

    /**
     * Replaces the content the trace must not copy before any JSON is produced: an oversized data URI
     * becomes a short placeholder instead of a multi-megabyte string in the span, and an oversized text
     * part is head/tail truncated. The request itself is never touched.
     */
    private static List<ai.core.llm.domain.Message> traceMessages(List<ai.core.llm.domain.Message> messages) {
        if (messages == null || messages.isEmpty()) return messages;
        var sanitized = new ArrayList<ai.core.llm.domain.Message>(messages.size());
        for (var message : messages) {
            sanitized.add(traceMessage(message));
        }
        return sanitized;
    }

    private static ai.core.llm.domain.Message traceMessage(ai.core.llm.domain.Message message) {
        if (message == null) return null;
        var copy = new ai.core.llm.domain.Message();
        copy.role = message.role;
        copy.content = traceContent(message.content);
        copy.reasoningContent = truncate(message.reasoningContent, MAX_TRACE_TEXT_CHARS);
        copy.name = message.name;
        copy.toolCallId = message.toolCallId;
        copy.toolCalls = message.toolCalls;
        return copy;
    }

    private static List<Content> traceContent(List<Content> content) {
        if (content == null || content.isEmpty()) return content;
        var sanitized = new ArrayList<Content>(content.size());
        for (var part : content) {
            sanitized.add(traceContent(part));
        }
        return sanitized;
    }

    private static Content traceContent(Content part) {
        if (part == null || part.type == null) return part;
        if (part.type == Content.ContentType.IMAGE_URL && part.imageUrl != null && part.imageUrl.url != null
                && part.imageUrl.url.startsWith("data:")) {
            var bytes = decodedBytes(part.imageUrl.url);
            if (bytes > MAX_INLINE_TRACE_IMAGE_BYTES) {
                return Content.of(String.format("[image omitted from trace: %d bytes]", bytes));
            }
            return part;
        }
        if (part.type == Content.ContentType.FILE && part.file != null && part.file.fileData != null
                && part.file.fileData.startsWith("data:") && part.file.fileData.length() > MAX_INLINE_TRACE_IMAGE_BYTES) {
            return Content.of(String.format("[file omitted from trace: %d bytes]", decodedBytes(part.file.fileData)));
        }
        if (part.type == Content.ContentType.TEXT && part.text != null && part.text.length() > MAX_TRACE_TEXT_CHARS) {
            return Content.of(truncate(part.text, MAX_TRACE_TEXT_CHARS));
        }
        return part;
    }

    /**
     * Second level: keep the shape (roles, short text, tool names) when the full input is over the cap.
     */
    private static String serializeSummary(CompletionRequest request, List<ai.core.llm.domain.Message> messages) {
        var input = new LinkedHashMap<String, Object>();
        var summaries = new ArrayList<Map<String, Object>>();
        if (messages != null) {
            for (var message : messages) {
                var entry = new LinkedHashMap<String, Object>();
                entry.put("role", message.role == null ? "unknown" : message.role.name().toLowerCase(Locale.ROOT));
                var text = truncate(message.getJoinedTextContent(), SUMMARY_TEXT_CHARS);
                if (text != null) {
                    entry.put("content", text);
                }
                if (message.toolCalls != null && !message.toolCalls.isEmpty()) {
                    entry.put("tool_calls", message.toolCalls.stream()
                            .map(call -> call == null || call.function == null ? null : call.function.name)
                            .filter(Objects::nonNull)
                            .toList());
                }
                summaries.add(entry);
            }
        }
        input.put("messages", summaries);
        if (request.tools != null && !request.tools.isEmpty()) {
            input.put("tools", request.tools.stream()
                    .map(tool -> tool == null || tool.function == null ? null : tool.function.name)
                    .filter(Objects::nonNull)
                    .toList());
        }
        input.put("truncated", Boolean.TRUE);
        return JsonUtil.toJson(input);
    }

    /**
     * Last level: a single bounded string, so the span attribute cannot grow past the cap even with a
     * pathological number of messages. Always valid JSON.
     */
    private static String compactSummary(List<ai.core.llm.domain.Message> messages) {
        var text = new StringBuilder();
        if (messages != null) {
            for (var message : messages) {
                text.append(message.role == null ? "unknown" : message.role.name().toLowerCase(Locale.ROOT))
                        .append(": ")
                        .append(truncate(message.getJoinedTextContent(), SUMMARY_TEXT_CHARS))
                        .append('\n');
                if (text.length() > COMPACT_SUMMARY_CHARS) break;
            }
        }
        var input = new LinkedHashMap<String, Object>();
        input.put("summary", truncate(text.toString(), COMPACT_SUMMARY_CHARS));
        input.put("truncated", Boolean.TRUE);
        return JsonUtil.toJson(input);
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) return text;
        var head = maxChars * 2 / 3;
        var tail = maxChars - head;
        return text.substring(0, head) + "…[truncated " + (text.length() - maxChars) + " chars]…"
                + text.substring(text.length() - tail);
    }

    private static long decodedBytes(String dataUri) {
        var comma = dataUri.indexOf(',');
        if (comma < 0) return 0;
        return (dataUri.length() - comma - 1L) / 4 * 3;
    }

    private static int utf8Length(CharSequence value) {
        var bytes = 0;
        var index = 0;
        while (index < value.length()) {
            var codePoint = Character.codePointAt(value, index);
            bytes += codePoint < 0x80 ? 1 : codePoint < 0x800 ? 2 : codePoint < 0x10000 ? 3 : 4;
            index += Character.charCount(codePoint);
        }
        return bytes;
    }

    private LLMTraceInput() {
    }

    record TraceInput(String json, boolean truncated, int bytes) {
    }
}
