package ai.core.agent.doomloop;

import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.tool.ToolCallResult;

import java.util.List;

/**
 * Detects consecutive failed tool calls for the same tool name even when arguments vary between retries.
 *
 * @author Stephen
 */
public class ErrorStreakStrategy implements DoomLoopStrategy {
    static final int DEFAULT_THRESHOLD = 3;
    static final int DEFAULT_BLOCK_OFFSET = 2;
    private static final String WAIT_TIMEOUT_PREFIX = "WAIT_TIMEOUT:";
    private static final String ERROR_PREFIX = "Error:";
    private static final String FAILED_PREFIX = "Failed:";
    private static final String TOOL_TAG_PREFIX = "[TOOL_";

    static boolean isWaitTimeout(String text) {
        if (text == null) return false;
        var trimmed = text.stripLeading();
        var reason = trimmed.startsWith(ERROR_PREFIX)
                ? trimmed.substring(ERROR_PREFIX.length()).stripLeading()
                : trimmed;
        return reason.startsWith(WAIT_TIMEOUT_PREFIX);
    }

    static boolean isErrorText(String text) {
        if (text == null || text.isBlank() || isWaitTimeout(text)) return false;
        var trimmed = text.stripLeading();
        return trimmed.startsWith(ERROR_PREFIX)
                || trimmed.startsWith(FAILED_PREFIX)
                || trimmed.startsWith(TOOL_TAG_PREFIX);
    }

    private final int threshold;
    private final int blockThreshold;
    private String streakTool;
    private int streakCount;
    private String lastDetectedMessage;

    public ErrorStreakStrategy() {
        this(DEFAULT_THRESHOLD, DEFAULT_THRESHOLD + DEFAULT_BLOCK_OFFSET);
    }

    public ErrorStreakStrategy(int threshold) {
        this(threshold, threshold + DEFAULT_BLOCK_OFFSET);
    }

    public ErrorStreakStrategy(int threshold, int blockThreshold) {
        this.threshold = threshold;
        this.blockThreshold = Math.max(threshold, blockThreshold);
    }

    @Override
    public boolean detect(CompletionRequest request, ExecutionContext context) {
        lastDetectedMessage = null;
        resetStreak();
        if (request == null || request.messages == null || request.messages.isEmpty()) return false;

        scanTrailingErrors(request.messages);
        if (streakCount >= threshold && streakTool != null) {
            lastDetectedMessage = String.format(
                    "[SYSTEM WARNING] Detected error streak: tool '%s' failed %d times consecutively. "
                            + "Do not keep retrying the same failing approach; inspect the root cause, change strategy, or ask the user for help.",
                    streakTool, streakCount);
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
        if (call == null || call.function == null || call.function.name == null) return null;
        var name = call.function.name;
        if (streakCount >= blockThreshold && name.equals(streakTool)) {
            return "[DOOM_LOOP_BLOCKED] Tool '" + name + "' was blocked after " + streakCount
                    + " consecutive failures. Do NOT retry the same failing approach; inspect the root cause, switch strategy, or ask the user.";
        }
        return null;
    }

    @Override
    public void afterTool(FunctionCall call, ExecutionContext context, ToolCallResult result) {
        if (call == null || call.function == null || call.function.name == null) return;
        if (result == null || isWaitTimeout(result.getResult()) || isWaitTimeout(result.toResultForLLM())) {
            resetStreak();
            return;
        }
        if (result.isFailed() || isErrorText(result.getResult())) {
            recordFailure(call.function.name);
        } else {
            resetStreak();
        }
    }

    @Override
    public void reset() {
        resetStreak();
        lastDetectedMessage = null;
    }

    private void resetStreak() {
        streakTool = null;
        streakCount = 0;
    }

    private void recordFailure(String toolName) {
        if (toolName.equals(streakTool)) {
            streakCount++;
        } else {
            streakTool = toolName;
            streakCount = 1;
        }
    }

    private void scanTrailingErrors(List<Message> messages) {
        String targetTool = null;
        int count = 0;
        for (int i = messages.size() - 1; i >= 0; i--) {
            var msg = messages.get(i);
            if (RoleType.USER.equals(msg.role)) break;
            if (!RoleType.TOOL.equals(msg.role)) continue;
            var text = msg.getTextContent();
            if (isWaitTimeout(text) || !isErrorText(text)) break;
            var toolName = resolveToolName(msg, messages, i);
            if (toolName == null) break;
            if (targetTool == null) {
                targetTool = toolName;
                count = 1;
            } else if (targetTool.equals(toolName)) {
                count++;
            } else {
                break;
            }
        }
        streakTool = targetTool;
        streakCount = count;
    }

    private String resolveToolName(Message toolMsg, List<Message> messages, int toolIndex) {
        if (toolMsg.name != null && !toolMsg.name.isBlank()) return toolMsg.name;
        if (toolMsg.toolCallId == null) return null;
        for (int i = toolIndex - 1; i >= 0; i--) {
            var candidate = messages.get(i);
            if (RoleType.ASSISTANT.equals(candidate.role) && candidate.toolCalls != null) {
                var matched = findToolName(candidate.toolCalls, toolMsg.toolCallId);
                if (matched != null) return matched;
            }
        }
        return null;
    }

    private String findToolName(List<FunctionCall> toolCalls, String callId) {
        for (var call : toolCalls) {
            if (call != null && call.function != null && callId.equals(call.id)) {
                return call.function.name;
            }
        }
        return null;
    }
}
