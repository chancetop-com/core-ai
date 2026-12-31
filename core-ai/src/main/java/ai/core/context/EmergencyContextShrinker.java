package ai.core.context;

import ai.core.document.Tokenizer;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.sandbox.Sandbox;
import ai.core.utils.MessageTokenCounterUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic fallback that shrinks an oversized message list when LLM summarization cannot
 * bring the conversation below the model context window.
 *
 * @author stephen
 */
public final class EmergencyContextShrinker {
    private static final Logger LOGGER = LoggerFactory.getLogger(EmergencyContextShrinker.class);
    private static final double TARGET_WINDOW_RATIO = 0.85;
    private static final int MIN_STAGE1_CLEARABLE_TOKENS = 100;
    private static final int MIN_TRUNCATE_ELIGIBLE_TOKENS = 200;
    private static final int MIN_TRUNCATED_CONTENT_TOKENS = 60;
    private static final int TRUNCATION_NOTICE_OVERHEAD_TOKENS = 45;

    public static List<Message> shrink(List<Message> messages, int maxContextTokens,
                                       String sessionId, Sandbox sandbox, boolean archiveEnabled) {
        if (messages == null || messages.isEmpty() || maxContextTokens <= 0) {
            return messages;
        }
        int targetTokens = Math.max(1, (int) (maxContextTokens * TARGET_WINDOW_RATIO));
        int initialTokens = MessageTokenCounterUtil.count(messages);
        if (initialTokens <= targetTokens) {
            return messages;
        }

        var state = new ShrinkState(new ArrayList<>(messages), initialTokens, targetTokens,
                new SpillTarget(sessionId, sandbox, archiveEnabled));
        clearBulkyToolMessages(state);
        if (state.currentTokens > state.targetTokens) {
            truncateOversizedMessages(state);
        }
        if (!state.changed || state.currentTokens >= initialTokens) {
            return messages;
        }

        LOGGER.warn("Emergency context shrinker reduced tokens {} -> {} (target={})",
                initialTokens, state.currentTokens, targetTokens);
        return state.messages;
    }

    private static void clearBulkyToolMessages(ShrinkState state) {
        int size = state.messages.size();
        for (int i = 0; i < size; i++) {
            if (state.currentTokens <= state.targetTokens) {
                return;
            }
            Message msg = state.messages.get(i);
            if (isStage1ClearableTool(msg)) {
                clearToolMessageAt(state, i, msg);
            }
        }
    }

    private static boolean isStage1ClearableTool(Message msg) {
        if (msg == null || msg.role != RoleType.TOOL || !ToolResultMicroCompactor.isTextOnly(msg)) {
            return false;
        }
        String text = msg.getJoinedTextContent();
        if (text == null || text.isBlank() || ToolResultMicroCompactor.isProtectedToolMessage(msg, text)
                || ToolResultMicroCompactor.isAlreadyCleared(text)) {
            return false;
        }
        return MessageTokenCounterUtil.count(msg) > MIN_STAGE1_CLEARABLE_TOKENS;
    }

    private static void clearToolMessageAt(ShrinkState state, int index, Message msg) {
        String text = msg.getJoinedTextContent();
        int oldTokens = MessageTokenCounterUtil.count(msg);
        String spillPath = resolveSpillPath(ToolResultMicroCompactor.toolLabel(msg.name), text, state.spillTarget);
        Message replacement = ToolResultMicroCompactor.buildClearedToolMessage(msg, oldTokens, spillPath);
        int newTokens = MessageTokenCounterUtil.count(replacement);
        if (newTokens < oldTokens) {
            state.replace(index, replacement, oldTokens - newTokens);
        }
    }

    private static void truncateOversizedMessages(ShrinkState state) {
        List<Integer> order = stage2CandidateOrder(state.messages);
        for (int index : order) {
            if (state.currentTokens <= state.targetTokens) {
                return;
            }
            shrinkMessageAt(state, index);
        }
    }

    private static List<Integer> stage2CandidateOrder(List<Message> messages) {
        int lastUserIndex = findLastUserIndex(messages);
        List<Integer> toolIndices = new ArrayList<>();
        List<Integer> olderConversation = new ArrayList<>();
        List<Integer> tailConversation = new ArrayList<>();

        for (int i = 0; i < messages.size(); i++) {
            Message msg = messages.get(i);
            if (msg == null || msg.role == RoleType.SYSTEM) {
                continue;
            }
            if (msg.role == RoleType.TOOL) {
                toolIndices.add(i);
            } else if (lastUserIndex >= 0 && i >= lastUserIndex) {
                tailConversation.add(i);
            } else {
                olderConversation.add(i);
            }
        }

        List<Integer> order = new ArrayList<>(toolIndices.size() + olderConversation.size() + tailConversation.size());
        order.addAll(toolIndices);
        order.addAll(olderConversation);
        order.addAll(tailConversation);
        return order;
    }

    private static int findLastUserIndex(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message msg = messages.get(i);
            if (msg != null && msg.role == RoleType.USER) {
                return i;
            }
        }
        return -1;
    }

    private static void shrinkMessageAt(ShrinkState state, int index) {
        Message msg = state.messages.get(index);
        Message current = stripReasoningIfOversized(state, index, msg);
        if (state.currentTokens <= state.targetTokens) {
            return;
        }
        truncateTextIfOversized(state, index, current);
    }

    private static Message stripReasoningIfOversized(ShrinkState state, int index, Message msg) {
        if (msg.role != RoleType.ASSISTANT || msg.reasoningContent == null || msg.reasoningContent.isBlank()) {
            return msg;
        }
        int reasoningTokens = Tokenizer.tokenCount(msg.reasoningContent);
        if (reasoningTokens <= 0) {
            return msg;
        }
        Message withoutReasoning = copyWith(msg, msg.content, null);
        state.replace(index, withoutReasoning, reasoningTokens);
        return withoutReasoning;
    }

    private static void truncateTextIfOversized(ShrinkState state, int index, Message msg) {
        String text = msg.getJoinedTextContent();
        if (text == null || text.isBlank()) {
            return;
        }
        int textTokens = Tokenizer.tokenCount(text);
        if (textTokens <= MIN_TRUNCATE_ELIGIBLE_TOKENS) {
            return;
        }

        int excess = state.currentTokens - state.targetTokens;
        int keepTokens = Math.max(MIN_TRUNCATED_CONTENT_TOKENS, textTokens - excess - TRUNCATION_NOTICE_OVERHEAD_TOKENS);
        if (keepTokens >= textTokens) {
            return;
        }

        String spillLabel = msg.role == RoleType.TOOL
                ? ToolResultMicroCompactor.toolLabel(msg.name)
                : msg.role.name();
        String spillPath = resolveSpillPath(spillLabel, text, state.spillTarget);
        String truncatedText = truncateWithHeadAndTail(text, keepTokens, spillPath);
        List<Content> updatedContent = replaceTextParts(msg.content, truncatedText);
        Message replacement = copyWith(msg, updatedContent, msg.reasoningContent);

        int oldTokens = MessageTokenCounterUtil.count(msg);
        int newTokens = MessageTokenCounterUtil.count(replacement);
        if (newTokens < oldTokens) {
            state.replace(index, replacement, oldTokens - newTokens);
        }
    }

    private static String truncateWithHeadAndTail(String text, int keepTokens, String spillPath) {
        List<Integer> tokens = Tokenizer.encode(text);
        int total = tokens.size();
        if (total <= keepTokens) {
            return text;
        }
        int headTokens = Math.max(1, (int) (keepTokens * 0.6));
        int tailTokens = Math.max(1, keepTokens - headTokens);
        if (headTokens + tailTokens >= total) {
            headTokens = Math.max(1, total / 3);
            tailTokens = Math.max(1, total / 4);
        }
        String head = Tokenizer.decode(tokens.subList(0, headTokens));
        String tail = Tokenizer.decode(tokens.subList(total - tailTokens, total));
        int omitted = Math.max(1, total - headTokens - tailTokens);
        String spillNote = spillPath != null && !spillPath.isBlank() ? "; full content saved at " + spillPath : "";
        return head + "\n\n[Truncated for context limit: ~" + omitted + " tokens omitted" + spillNote + "]\n\n" + tail;
    }

    private static List<Content> replaceTextParts(List<Content> originalParts, String truncatedText) {
        List<Content> updated = new ArrayList<>();
        updated.add(Content.of(truncatedText));
        if (originalParts != null) {
            for (Content part : originalParts) {
                if (part != null && part.type != null && part.type != Content.ContentType.TEXT) {
                    updated.add(part);
                }
            }
        }
        return updated;
    }

    private static String resolveSpillPath(String label, String text, SpillTarget target) {
        String existing = ToolResultMicroCompactor.extractExistingSpillPath(text);
        if (existing != null) {
            return existing;
        }
        if (!target.archiveEnabled()) {
            return null;
        }
        return SessionSpillStore.store(label, text, target.sessionId(), target.sandbox());
    }

    private static Message copyWith(Message original, List<Content> content, String reasoningContent) {
        var copy = new Message();
        copy.role = original.role;
        copy.content = content;
        copy.reasoningContent = reasoningContent;
        copy.name = original.name;
        copy.toolCallId = original.toolCallId;
        copy.toolCalls = original.toolCalls;
        copy.copyTrackingIdFrom(original);
        return copy;
    }

    private EmergencyContextShrinker() {
    }

    private record SpillTarget(String sessionId, Sandbox sandbox, boolean archiveEnabled) {
    }

    private static final class ShrinkState {
        private final List<Message> messages;
        private final int targetTokens;
        private final SpillTarget spillTarget;
        private int currentTokens;
        private boolean changed;

        private ShrinkState(List<Message> messages, int currentTokens, int targetTokens, SpillTarget spillTarget) {
            this.messages = messages;
            this.currentTokens = currentTokens;
            this.targetTokens = targetTokens;
            this.spillTarget = spillTarget;
        }

        private void replace(int index, Message replacement, int savedTokens) {
            messages.set(index, replacement);
            currentTokens -= savedTokens;
            changed = true;
        }
    }
}
