package ai.core.agent.doomloop;

import ai.core.agent.ExecutionContext;
import ai.core.agent.internal.ToolCallFingerprint;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.tool.ToolCallResult;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Detects repetitive identical or cyclic tool calls and escalates from warning to circuit-breaker blocking.
 *
 * @author Stephen
 */
public class RepetitiveCallStrategy implements DoomLoopStrategy {
    static final int DEFAULT_WINDOW_SIZE = 6;
    static final int DEFAULT_THRESHOLD = 3;
    static final int DEFAULT_BLOCK_OFFSET = 2;
    static final int MIN_CYCLE_BLOCK_REPEATS = 3;
    static final String WAIT_TIMEOUT_PREFIX = "WAIT_TIMEOUT:";
    private static final String ERROR_PREFIX = "Error: ";

    private static boolean isWaitTimeout(String text) {
        if (text == null) return false;
        var reason = text.startsWith(ERROR_PREFIX) ? text.substring(ERROR_PREFIX.length()) : text;
        return reason.startsWith(WAIT_TIMEOUT_PREFIX);
    }

    private static Set<String> pendingWaitCallIds(List<Message> messages) {
        var ids = new HashSet<String>();
        for (var msg : messages) {
            if (!RoleType.TOOL.equals(msg.role) || msg.toolCallId == null) continue;
            if (isWaitTimeout(msg.getTextContent())) ids.add(msg.toolCallId);
        }
        return ids;
    }

    private final int windowSize;
    private final int threshold;
    private final int blockThreshold;
    private final int historyLimit;
    private final List<ToolCallFingerprint> recentFingerprints = new ArrayList<>();
    private String lastDetectedMessage;

    public RepetitiveCallStrategy() {
        this(DEFAULT_WINDOW_SIZE, DEFAULT_THRESHOLD);
    }

    public RepetitiveCallStrategy(int windowSize, int threshold) {
        this(windowSize, threshold, threshold + DEFAULT_BLOCK_OFFSET);
    }

    public RepetitiveCallStrategy(int windowSize, int threshold, int blockThreshold) {
        this.windowSize = windowSize;
        this.threshold = threshold;
        this.blockThreshold = Math.max(threshold, blockThreshold);
        this.historyLimit = Math.max(windowSize, Math.max(this.blockThreshold, windowSize / 2 * MIN_CYCLE_BLOCK_REPEATS));
    }

    @Override
    public boolean detect(CompletionRequest request, ExecutionContext context) {
        lastDetectedMessage = null;
        var history = extractRecentFingerprints(request, historyLimit);
        recentFingerprints.clear();
        recentFingerprints.addAll(history);

        var window = history.size() > windowSize
                ? history.subList(history.size() - windowSize, history.size())
                : history;
        if (window.size() < threshold) return false;

        var consecutive = detectConsecutiveRepeat(window);
        if (consecutive != null) {
            lastDetectedMessage = consecutive;
            return true;
        }
        var cyclic = detectCyclicPattern(window);
        if (cyclic != null) {
            lastDetectedMessage = cyclic;
            return true;
        }
        return false;
    }

    @Override
    public String warningMessage() {
        return lastDetectedMessage != null ? lastDetectedMessage : "";
    }

    @Override
    public String blockReason(FunctionCall call, ExecutionContext context) {
        if (call == null || call.function == null || recentFingerprints.isEmpty()) return null;
        var incoming = ToolCallFingerprint.of(call);
        if (shouldBlockConsecutive(incoming) || shouldBlockCycle(incoming)) {
            return "[DOOM_LOOP_BLOCKED] Tool '" + call.function.name
                    + "' was blocked by the circuit breaker after repeated identical calls without progress. "
                    + "You MUST change your strategy or ask the user for help.";
        }
        return null;
    }

    @Override
    public void afterTool(FunctionCall call, ExecutionContext context, ToolCallResult result) {
        if (call == null || call.function == null) return;
        if (result != null && (isWaitTimeout(result.getResult()) || isWaitTimeout(result.toResultForLLM()))) {
            recentFingerprints.clear();
            return;
        }
        recentFingerprints.add(ToolCallFingerprint.of(call));
        while (recentFingerprints.size() > historyLimit) {
            recentFingerprints.removeFirst();
        }
    }

    @Override
    public void reset() {
        recentFingerprints.clear();
        lastDetectedMessage = null;
    }

    List<ToolCallFingerprint> extractRecentFingerprints(CompletionRequest request) {
        return extractRecentFingerprints(request, windowSize);
    }

    private List<ToolCallFingerprint> extractRecentFingerprints(CompletionRequest request, int limit) {
        var pendingWaits = pendingWaitCallIds(request.messages);
        var fingerprints = new ArrayList<ToolCallFingerprint>();
        for (int i = request.messages.size() - 1; i >= 0 && fingerprints.size() < limit; i--) {
            var msg = request.messages.get(i);
            if (RoleType.USER.equals(msg.role)) return fingerprints;
            if (RoleType.ASSISTANT.equals(msg.role) && msg.toolCalls != null
                    && collectToolCalls(msg.toolCalls, pendingWaits, fingerprints, limit)) {
                return fingerprints;
            }
        }
        return fingerprints;
    }

    private boolean collectToolCalls(List<FunctionCall> toolCalls, Set<String> pendingWaits,
                                     List<ToolCallFingerprint> fingerprints, int limit) {
        for (int j = toolCalls.size() - 1; j >= 0 && fingerprints.size() < limit; j--) {
            var call = toolCalls.get(j);
            if (call.id != null && pendingWaits.contains(call.id)) return true;
            fingerprints.addFirst(ToolCallFingerprint.of(call));
        }
        return false;
    }

    String detectConsecutiveRepeat(List<ToolCallFingerprint> list) {
        if (list.isEmpty()) return null;
        var last = list.getLast();
        int count = countTrailingMatches(list, last);
        if (count >= threshold) {
            return String.format(
                    "[SYSTEM WARNING] Detected doom loop: tool '%s' called %d times consecutively with same arguments. "
                            + "You are repeating the same action without making progress. "
                            + "Please try a different approach or ask the user for help.",
                    last.getToolName(), count);
        }
        return null;
    }

    String detectCyclicPattern(List<ToolCallFingerprint> list) {
        for (int patternLen = 2; patternLen <= list.size() / 2; patternLen++) {
            int repeats = countPatternRepeats(list, patternLen);
            if (repeats >= 2) {
                return String.format(
                        "[SYSTEM WARNING] Detected cyclic doom loop: pattern of length %d repeated %d times. "
                                + "You are repeating the same sequence without making progress. "
                                + "Please try a different approach or ask the user for help.",
                        patternLen, repeats);
            }
        }
        return null;
    }

    private boolean shouldBlockConsecutive(ToolCallFingerprint incoming) {
        if (recentFingerprints.size() < blockThreshold) return false;
        if (!incoming.equals(recentFingerprints.getLast())) return false;
        return countTrailingMatches(recentFingerprints, incoming) >= blockThreshold;
    }

    private boolean shouldBlockCycle(ToolCallFingerprint incoming) {
        int maxPatternLen = Math.min(windowSize / 2, recentFingerprints.size() / MIN_CYCLE_BLOCK_REPEATS);
        for (int patternLen = 2; patternLen <= maxPatternLen; patternLen++) {
            if (!hasDistinctElements(recentFingerprints, patternLen)) continue;
            if (countPatternRepeats(recentFingerprints, patternLen) < MIN_CYCLE_BLOCK_REPEATS) continue;
            var expectedNext = recentFingerprints.get(recentFingerprints.size() - patternLen);
            if (incoming.equals(expectedNext)) return true;
        }
        return false;
    }

    private int countTrailingMatches(List<ToolCallFingerprint> list, ToolCallFingerprint target) {
        int count = 0;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).equals(target)) count++;
            else break;
        }
        return count;
    }

    private boolean hasDistinctElements(List<ToolCallFingerprint> list, int patternLen) {
        int start = list.size() - patternLen;
        var first = list.get(start);
        for (int i = start + 1; i < list.size(); i++) {
            if (!list.get(i).equals(first)) return true;
        }
        return false;
    }

    private int countPatternRepeats(List<ToolCallFingerprint> list, int patternLen) {
        int repeats = 1;
        for (int i = list.size() - 2 * patternLen; i >= 0; i -= patternLen) {
            if (!matchesPattern(list, i, patternLen)) break;
            repeats++;
        }
        return repeats;
    }

    private boolean matchesPattern(List<ToolCallFingerprint> list, int offset, int patternLen) {
        for (int j = 0; j < patternLen; j++) {
            if (!list.get(offset + j).equals(list.get(list.size() - patternLen + j))) {
                return false;
            }
        }
        return true;
    }
}
