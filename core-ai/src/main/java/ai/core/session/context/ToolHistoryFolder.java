package ai.core.session.context;

import ai.core.llm.domain.Content;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @author xander
 */
public final class ToolHistoryFolder {
    private static final int MAX_FOLDED_ARG_CHARS = 2000;
    private static final int MAX_FOLDED_RESULT_CHARS = 8000;

    public static List<Message> fold(List<Message> messages) {
        if (messages == null || messages.isEmpty()) return List.of();
        var toolResultsByCallId = collectToolResults(messages);
        var folded = new ArrayList<Message>(messages.size());
        for (var message : messages) {
            if (message == null || message.role == RoleType.TOOL) continue;
            if (message.role == RoleType.ASSISTANT && message.toolCalls != null && !message.toolCalls.isEmpty()) {
                var text = formatAssistantWithTools(message, toolResultsByCallId);
                if (!text.isBlank()) {
                    appendOrMerge(folded, Message.of(RoleType.ASSISTANT, text));
                }
                continue;
            }
            var copy = MessageSerializer.deepCopy(message);
            copy.toolCalls = null;
            copy.toolCallId = null;
            copy.name = null;
            appendOrMerge(folded, copy);
        }
        return folded;
    }

    private static Map<String, String> collectToolResults(List<Message> messages) {
        var results = new LinkedHashMap<String, String>();
        for (var message : messages) {
            if (message != null && message.role == RoleType.TOOL && message.toolCallId != null) {
                var text = message.getJoinedTextContent();
                results.put(message.toolCallId, text == null ? "" : text);
            }
        }
        return results;
    }

    private static String formatAssistantWithTools(Message message, Map<String, String> toolResultsByCallId) {
        var sb = new StringBuilder(128);
        var existingText = message.getJoinedTextContent();
        if (existingText != null && !existingText.isBlank()) {
            sb.append(existingText.trim());
        }
        for (var call : message.toolCalls) {
            if (call == null) continue;
            var name = call.function != null && call.function.name != null ? call.function.name : "unknown_tool";
            var args = call.function != null && call.function.arguments != null ? truncate(call.function.arguments, MAX_FOLDED_ARG_CHARS) : "";
            var result = call.id != null ? toolResultsByCallId.get(call.id) : null;
            if (!sb.isEmpty()) sb.append("\n\n");
            sb.append("[Tool Call: ").append(name);
            if (!args.isBlank()) sb.append(" args=").append(args);
            sb.append(']');
            if (result != null && !result.isBlank()) {
                sb.append("\n[Tool Result: ").append(name).append("]\n").append(truncate(result, MAX_FOLDED_RESULT_CHARS));
            }
        }
        return sb.toString();
    }

    private static void appendOrMerge(List<Message> target, Message incoming) {
        if (target.isEmpty()) {
            target.add(incoming);
            return;
        }
        var last = target.getLast();
        if (last.role == incoming.role && isTextOnly(last) && isTextOnly(incoming)) {
            var left = last.getJoinedTextContent();
            var right = incoming.getJoinedTextContent();
            if (left == null || left.isBlank()) {
                target.set(target.size() - 1, incoming);
            } else if (right != null && !right.isBlank()) {
                target.set(target.size() - 1, Message.of(last.role, left + "\n\n" + right));
            }
            return;
        }
        target.add(incoming);
    }

    private static boolean isTextOnly(Message message) {
        if (message.content == null || message.content.isEmpty()) return true;
        for (var part : message.content) {
            if (part.type != Content.ContentType.TEXT) return false;
        }
        return true;
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) return text;
        return text.substring(0, maxChars) + "...[truncated]";
    }

    private ToolHistoryFolder() {
    }
}
