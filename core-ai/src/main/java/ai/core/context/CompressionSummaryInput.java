package ai.core.context;

import ai.core.document.Tokenizer;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.prompt.Prompts;
import ai.core.utils.MessageTokenCounterUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Keeps a summary request inside the window after a learned limit lowers it: a rejected request may
 * be larger than the summary model can take, and the recovery compression must not overflow itself.
 *
 * @author stephen
 */
final class CompressionSummaryInput {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompressionSummaryInput.class);
    private static final double INPUT_RATIO = 0.9;
    private static final int MIN_INPUT_TOKENS = 2000;
    private static final int PROMPT_OVERHEAD_TOKENS = 500;

    static Prepared prepare(List<Message> messages, int maxContextTokens, int maxSummaryTokens) {
        String previousSummary = Tokenizer.truncate(previousSummary(messages), maxSummaryTokens);
        var conversation = messages.stream()
            .filter(message -> !isCompressionMessage(message))
            .toList();
        int reserved = PROMPT_OVERHEAD_TOKENS + (previousSummary.isBlank() ? 0 : Tokenizer.tokenCount(previousSummary));
        String content = format(fit(conversation, maxContextTokens, maxSummaryTokens, reserved));
        return new Prepared(previousSummary, content);
    }

    static String prompt(Prepared prepared, int wordLimit) {
        String previousSummary = prepared.previousSummary().isBlank() ? "(none)" : prepared.previousSummary();
        String conversation = prepared.conversation().isBlank() ? "(no new messages)" : prepared.conversation();
        return String.format(Prompts.COMPRESSION_PROMPT, wordLimit, previousSummary, conversation);
    }

    static List<Message> fit(List<Message> messages, int maxContextTokens, int maxSummaryTokens, int reservedTokens) {
        int budget = Math.max(MIN_INPUT_TOKENS, (int) (maxContextTokens * INPUT_RATIO) - maxSummaryTokens - reservedTokens);
        if (MessageTokenCounterUtil.count(messages) <= budget) {
            return messages;
        }

        var kept = new ArrayList<Message>();
        int tokens = 0;
        for (int i = messages.size() - 1; i >= 0; i--) {
            var message = messages.get(i);
            int messageTokens = MessageTokenCounterUtil.count(message);
            if (tokens + messageTokens > budget && !kept.isEmpty()) {
                break;
            }
            kept.add(0, message);
            tokens += messageTokens;
        }
        LOGGER.warn("summary input truncated to the most recent {} messages (~{} tokens) to fit the context window", kept.size(), tokens);
        return kept;
    }

    static String format(List<Message> messages) {
        StringBuilder sb = new StringBuilder(1024);
        for (Message msg : messages) {
            if (msg.role == RoleType.SYSTEM) {
                continue;
            }

            if (msg.toolCalls != null && !msg.toolCalls.isEmpty()) {
                String toolNames = msg.toolCalls.stream()
                        .map(tc -> tc.function != null ? tc.function.name : "unknown")
                        .collect(Collectors.joining(", "));
                sb.append("Assistant: [Called tools: ").append(toolNames).append("]\n");
            }

            String joined = msg.getJoinedTextContent();
            String content = joined != null ? joined : "";
            if (!content.isBlank()) {
                String role = switch (msg.role) {
                    case USER -> "User";
                    case ASSISTANT -> "Assistant";
                    case TOOL -> "Tool";
                    default -> "Unknown";
                };
                sb.append(role).append(": ").append(content).append('\n');
            }
        }
        return sb.toString();
    }

    private static String previousSummary(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message message = messages.get(i);
            if (isSummaryToolMessage(message)) {
                String summary = summaryFrom(message);
                if (summary != null) return summary;
            }
        }
        return "";
    }

    private static String summaryFrom(Message message) {
        String text = message.getJoinedTextContent();
        if (text == null || text.isBlank()) return null;
        int start = text.startsWith(Prompts.COMPRESSION_SUMMARY_PREFIX) ? Prompts.COMPRESSION_SUMMARY_PREFIX.length() : 0;
        int end = text.indexOf(Prompts.COMPRESSION_SUMMARY_SUFFIX, start);
        if (end < 0) end = text.length();
        return text.substring(start, end).trim();
    }

    private static boolean isCompressionMessage(Message message) {
        if (isSummaryToolMessage(message)) {
            return true;
        }
        if (message.role != RoleType.ASSISTANT || message.toolCalls == null) {
            return false;
        }
        return message.toolCalls.stream()
            .map(call -> call.function)
            .filter(function -> function != null)
            .anyMatch(function -> Compression.COMPRESSION_TOOL_NAME.equals(function.name));
    }

    private static boolean isSummaryToolMessage(Message message) {
        if (message.role != RoleType.TOOL) {
            return false;
        }
        if (Compression.COMPRESSION_TOOL_NAME.equals(message.name)) {
            return true;
        }
        String text = message.getTextContent();
        return text != null && text.startsWith(Prompts.COMPRESSION_SUMMARY_PREFIX);
    }

    private CompressionSummaryInput() {
    }

    record Prepared(String previousSummary, String conversation) {
        boolean isEmpty() {
            return previousSummary.isBlank() && conversation.isBlank();
        }
    }
}
