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
 * Cache-aware zero-LLM-cost micro-compaction that clears stale bulky tool results in discrete waves
 * before lossy LLM summarization is needed.
 *
 * @author stephen
 */
public final class ToolResultMicroCompactor {
    public static final double DEFAULT_MICRO_COMPACT_THRESHOLD = 0.70;
    public static final int DEFAULT_KEEP_RECENT_TOOL_RESULTS = 6;
    public static final int MIN_CLEARABLE_TOKENS = 300;
    public static final String CLEARED_MARKER_PREFIX = "[Cleared stale tool output:";

    private static final Logger LOGGER = LoggerFactory.getLogger(ToolResultMicroCompactor.class);
    private static final int SMALL_WINDOW_BOUNDARY = 20_000;
    private static final int BASE_CLEAR_AT_LEAST_TOKENS = 4_000;
    private static final String LEGACY_SUMMARY_PREFIX = "[Previous Conversation Summary]";
    private static final String ESTIMATED_SPILL_PATH = "/tmp/core-ai/session/tool_0000000000000_00000000.txt";
    private static final String TOOL_RESULT_TRUNCATED_HEADER = "[Tool result truncated]";
    private static final String TRUNCATED_NOTICE_PREFIX = "[Truncated for context limit:";
    private static final String FILE_PATH_PREFIX = "File path: ";
    private static final String FILE_PREFIX = "File: ";
    private static final String SAVED_TO_PREFIX = "Result saved to ";
    private static final String FULL_OUTPUT_SAVED_MARKER = "full output saved at ";
    private static final String FULL_CONTENT_SAVED_MARKER = "full content saved at ";

    public static List<Message> compact(List<Message> messages, int maxContextTokens,
                                        String sessionId, Sandbox sandbox, boolean archiveEnabled) {
        return compact(messages, maxContextTokens, DEFAULT_MICRO_COMPACT_THRESHOLD, sessionId, sandbox, archiveEnabled);
    }

    public static List<Message> compact(List<Message> messages, int maxContextTokens, double compressionTriggerThreshold,
                                        String sessionId, Sandbox sandbox, boolean archiveEnabled) {
        if (messages == null || messages.isEmpty() || maxContextTokens <= 0) {
            return messages;
        }
        int triggerTokens = effectiveTriggerTokens(maxContextTokens, compressionTriggerThreshold);
        int currentTokens = MessageTokenCounterUtil.count(messages);
        if (currentTokens < triggerTokens) {
            return messages;
        }

        List<Candidate> candidates = findEligibleStaleCandidates(messages, DEFAULT_KEEP_RECENT_TOOL_RESULTS);
        if (candidates.isEmpty()) {
            return messages;
        }

        int minSavings = clearAtLeastTokens(maxContextTokens);
        if (estimateReclaimableTokens(candidates, archiveEnabled) < minSavings) {
            return messages;
        }

        List<Message> compacted = applyWave(messages, candidates, new SpillTarget(sessionId, sandbox, archiveEnabled));
        int afterTokens = MessageTokenCounterUtil.count(compacted);
        if (afterTokens >= currentTokens) {
            return messages;
        }

        LOGGER.debug("Micro-compacted {} stale tool results: {} -> {} tokens", candidates.size(), currentTokens, afterTokens);
        return compacted;
    }

    static int effectiveTriggerTokens(int maxContextTokens, double compressionTriggerThreshold) {
        double effectiveRatio = Math.min(DEFAULT_MICRO_COMPACT_THRESHOLD, Math.max(0.0, compressionTriggerThreshold));
        return (int) (maxContextTokens * effectiveRatio);
    }

    static int clearAtLeastTokens(int maxContextTokens) {
        if (maxContextTokens <= 0) {
            return 0;
        }
        if (maxContextTokens < SMALL_WINDOW_BOUNDARY) {
            return Math.max(1, Math.min(BASE_CLEAR_AT_LEAST_TOKENS, maxContextTokens / 5));
        }
        return Math.max(BASE_CLEAR_AT_LEAST_TOKENS, maxContextTokens / 20);
    }

    static boolean isProtectedToolMessage(Message msg, String text) {
        if (Compression.COMPRESSION_TOOL_NAME.equals(msg.name)) {
            return true;
        }
        return text != null && text.startsWith(LEGACY_SUMMARY_PREFIX);
    }

    static boolean isTextOnly(Message msg) {
        if (msg.content == null || msg.content.isEmpty()) {
            return false;
        }
        for (Content part : msg.content) {
            if (part != null && part.type != null && part.type != Content.ContentType.TEXT) {
                return false;
            }
        }
        return true;
    }

    static boolean isAlreadyCleared(String text) {
        return text != null && text.startsWith(CLEARED_MARKER_PREFIX);
    }

    static String extractExistingSpillPath(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        if (text.startsWith(TOOL_RESULT_TRUNCATED_HEADER)) {
            return extractToolResultSpillPath(text);
        }
        if (text.startsWith(SAVED_TO_PREFIX)) {
            return extractFirstLineSavedToPath(text);
        }
        if (text.startsWith(CLEARED_MARKER_PREFIX)) {
            return extractNoticeSpillPath(text, CLEARED_MARKER_PREFIX, FULL_OUTPUT_SAVED_MARKER);
        }
        return extractNoticeSpillPath(text, TRUNCATED_NOTICE_PREFIX, FULL_CONTENT_SAVED_MARKER);
    }

    static Message buildClearedToolMessage(Message original, int originalTokens, String spillPath) {
        String notice = formatClearedNotice(toolLabel(original.name), originalTokens, spillPath);
        var copy = new Message();
        copy.role = RoleType.TOOL;
        copy.content = List.of(Content.of(notice));
        copy.name = original.name;
        copy.toolCallId = original.toolCallId;
        copy.copyTrackingIdFrom(original);
        return copy;
    }

    static String toolLabel(String name) {
        return name != null && !name.isBlank() ? name : "tool";
    }

    static String formatClearedNotice(String toolName, int removedTokens, String spillPath) {
        if (spillPath != null && !spillPath.isBlank()) {
            return CLEARED_MARKER_PREFIX + " " + toolName + ", ~" + removedTokens
                    + " tokens removed; full output saved at " + spillPath + "]";
        }
        return CLEARED_MARKER_PREFIX + " " + toolName + ", ~" + removedTokens + " tokens removed]";
    }

    private static List<Candidate> findEligibleStaleCandidates(List<Message> messages, int keepRecentToolResults) {
        List<Integer> toolIndices = new ArrayList<>();
        for (int i = 0; i < messages.size(); i++) {
            Message msg = messages.get(i);
            if (msg != null && msg.role == RoleType.TOOL && !isProtectedToolMessage(msg, msg.getJoinedTextContent())) {
                toolIndices.add(i);
            }
        }
        if (toolIndices.size() <= keepRecentToolResults) {
            return List.of();
        }

        int staleEnd = toolIndices.size() - keepRecentToolResults;
        List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < staleEnd; i++) {
            int msgIndex = toolIndices.get(i);
            Candidate candidate = toCandidate(msgIndex, messages.get(msgIndex));
            if (candidate != null) {
                candidates.add(candidate);
            }
        }
        return candidates;
    }

    private static Candidate toCandidate(int index, Message msg) {
        if (!isTextOnly(msg)) {
            return null;
        }
        String text = msg.getJoinedTextContent();
        if (text == null || text.isBlank() || isAlreadyCleared(text)) {
            return null;
        }
        int tokens = MessageTokenCounterUtil.count(msg);
        if (tokens <= MIN_CLEARABLE_TOKENS) {
            return null;
        }
        return new Candidate(index, msg, text, tokens, extractExistingSpillPath(text));
    }

    private static int estimateReclaimableTokens(List<Candidate> candidates, boolean archiveEnabled) {
        int total = 0;
        for (Candidate candidate : candidates) {
            String previewPath = candidate.existingSpillPath();
            if (previewPath == null && archiveEnabled) {
                previewPath = ESTIMATED_SPILL_PATH;
            }
            int noticeTokens = Tokenizer.tokenCount(
                    formatClearedNotice(toolLabel(candidate.message().name), candidate.tokens(), previewPath));
            total += Math.max(0, candidate.tokens() - noticeTokens);
        }
        return total;
    }

    private static List<Message> applyWave(List<Message> messages, List<Candidate> candidates, SpillTarget target) {
        List<Message> updated = new ArrayList<>(messages);
        for (Candidate candidate : candidates) {
            String spillPath = resolveSpillPath(candidate, target);
            Message replacement = buildClearedToolMessage(candidate.message(), candidate.tokens(), spillPath);
            if (MessageTokenCounterUtil.count(replacement) < candidate.tokens()) {
                updated.set(candidate.index(), replacement);
            }
        }
        return updated;
    }

    private static String resolveSpillPath(Candidate candidate, SpillTarget target) {
        if (candidate.existingSpillPath() != null) {
            return candidate.existingSpillPath();
        }
        if (!target.archiveEnabled()) {
            return null;
        }
        return SessionSpillStore.store(toolLabel(candidate.message().name), candidate.text(), target.sessionId(), target.sandbox());
    }

    private static String extractToolResultSpillPath(String text) {
        String fallback = null;
        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.startsWith(FILE_PATH_PREFIX)) {
                String path = line.substring(FILE_PATH_PREFIX.length()).trim();
                if (!path.isEmpty()) {
                    return path;
                }
            }
            if (fallback == null && line.startsWith(FILE_PREFIX)) {
                String path = line.substring(FILE_PREFIX.length()).trim();
                fallback = path.isEmpty() ? null : path;
            }
        }
        return fallback;
    }

    private static String extractFirstLineSavedToPath(String text) {
        int lineEnd = text.indexOf('\n');
        String firstLine = (lineEnd >= 0 ? text.substring(0, lineEnd) : text).trim();
        String remainder = firstLine.substring(SAVED_TO_PREFIX.length());
        int parenIndex = remainder.indexOf(" (");
        String path = (parenIndex >= 0 ? remainder.substring(0, parenIndex) : remainder).trim();
        return path.isEmpty() ? null : path;
    }

    private static String extractNoticeSpillPath(String text, String noticePrefix, String marker) {
        int noticeStart = text.indexOf(noticePrefix);
        if (noticeStart < 0) {
            return null;
        }
        int noticeEnd = text.indexOf(']', noticeStart);
        if (noticeEnd < 0) {
            return null;
        }
        String notice = text.substring(noticeStart, noticeEnd);
        int markerIndex = notice.indexOf(marker);
        if (markerIndex < 0) {
            return null;
        }
        String path = notice.substring(markerIndex + marker.length()).trim();
        return path.isEmpty() ? null : path;
    }

    private ToolResultMicroCompactor() {
    }

    private record Candidate(int index, Message message, String text, int tokens, String existingSpillPath) {
    }

    private record SpillTarget(String sessionId, Sandbox sandbox, boolean archiveEnabled) {
    }
}
