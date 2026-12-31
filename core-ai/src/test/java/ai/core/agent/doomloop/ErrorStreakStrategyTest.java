package ai.core.agent.doomloop;

import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link ErrorStreakStrategy}.
 *
 * @author Stephen
 */
class ErrorStreakStrategyTest {
    private static final String WAIT_TIMEOUT = "Error: WAIT_TIMEOUT: task t1 is still running after 300000ms";

    @Test
    void detectsConsecutiveErrorsWithVaryingArgumentsAndEscalatesToBlock() {
        var strategy = new ErrorStreakStrategy();
        var messages = new ArrayList<Message>();
        messages.add(Message.of(RoleType.USER, "run tests"));

        for (int i = 1; i <= 2; i++) {
            messages.add(assistantWithToolCall("c" + i, "run_bash_command", "{\"command\":\"cmd " + i + "\"}"));
            messages.add(toolResult("c" + i, "run_bash_command", "Error: exit code " + i));
        }
        assertFalse(strategy.detect(buildRequest(messages), null));
        assertNull(strategy.blockReason(FunctionCall.of("c3", "function", "run_bash_command", "{\"command\":\"cmd 3\"}"), null));

        messages.add(assistantWithToolCall("c3", "run_bash_command", "{\"command\":\"cmd 3\"}"));
        messages.add(toolResult("c3", "run_bash_command", "Failed: command failed"));
        assertTrue(strategy.detect(buildRequest(messages), null));
        assertTrue(strategy.warningMessage().contains("[SYSTEM WARNING]"));
        assertTrue(strategy.warningMessage().contains("run_bash_command"));
        assertNull(strategy.blockReason(FunctionCall.of("c4", "function", "run_bash_command", "{\"command\":\"cmd 4\"}"), null));

        messages.add(assistantWithToolCall("c4", "run_bash_command", "{\"command\":\"cmd 4\"}"));
        messages.add(toolResult("c4", "run_bash_command", "[TOOL_ERROR] bad flag"));
        messages.add(assistantWithToolCall("c5", "run_bash_command", "{\"command\":\"cmd 5\"}"));
        messages.add(toolResult("c5", "run_bash_command", "Error: still failing"));
        assertTrue(strategy.detect(buildRequest(messages), null));

        var blocked = strategy.blockReason(FunctionCall.of("c6", "function", "run_bash_command", "{\"command\":\"cmd 6\"}"), null);
        assertNotNull(blocked);
        assertTrue(blocked.contains("[DOOM_LOOP_BLOCKED]"));
        assertTrue(blocked.contains("5 consecutive failures"));
        assertNull(strategy.blockReason(FunctionCall.of("c6", "function", "read_file", "{\"path\":\"/a.txt\"}"), null));
    }

    @Test
    void ignoresWaitTimeoutsAndStopsAtSuccessBoundary() {
        var strategy = new ErrorStreakStrategy();
        var waitMessages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "wait"),
                assistantWithToolCall("c1", "async_task_output", "{\"action\":\"wait\"}"),
                toolResult("c1", "async_task_output", WAIT_TIMEOUT),
                assistantWithToolCall("c2", "async_task_output", "{\"action\":\"wait\"}"),
                toolResult("c2", "async_task_output", WAIT_TIMEOUT),
                assistantWithToolCall("c3", "async_task_output", "{\"action\":\"wait\"}"),
                toolResult("c3", "async_task_output", WAIT_TIMEOUT)
        ));
        assertFalse(strategy.detect(buildRequest(waitMessages), null));

        var brokenBySuccess = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "edit"),
                assistantWithToolCall("c1", "edit_file", "{\"a\":1}"),
                toolResult("c1", "edit_file", "Error: not found"),
                assistantWithToolCall("c2", "edit_file", "{\"a\":2}"),
                toolResult("c2", "edit_file", "Error: not found"),
                assistantWithToolCall("c3", "edit_file", "{\"a\":3}"),
                toolResult("c3", "edit_file", "updated successfully"),
                assistantWithToolCall("c4", "edit_file", "{\"a\":4}"),
                toolResult("c4", "edit_file", "Error: not found"),
                assistantWithToolCall("c5", "edit_file", "{\"a\":5}"),
                toolResult("c5", "edit_file", "Error: not found")
        ));
        assertFalse(strategy.detect(buildRequest(brokenBySuccess), null));
    }

    @Test
    void afterToolResetsOnSuccessOrWaitTimeoutAndTracksFailures() {
        var strategy = new ErrorStreakStrategy();
        for (int i = 1; i <= 5; i++) {
            strategy.afterTool(
                    FunctionCall.of("c" + i, "function", "edit_file", "{\"line\":" + i + "}"),
                    null,
                    ToolCallResult.failed("mismatch " + i));
        }
        assertNotNull(strategy.blockReason(FunctionCall.of("c6", "function", "edit_file", "{\"line\":6}"), null));

        strategy.afterTool(
                FunctionCall.of("c7", "function", "edit_file", "{\"line\":7}"),
                null,
                ToolCallResult.completed("ok"));
        assertNull(strategy.blockReason(FunctionCall.of("c8", "function", "edit_file", "{\"line\":8}"), null));

        for (int i = 1; i <= 5; i++) {
            strategy.afterTool(
                    FunctionCall.of("w" + i, "function", "async_task_output", "{\"id\":" + i + "}"),
                    null,
                    ToolCallResult.failed("WAIT_TIMEOUT: still running"));
        }
        assertNull(strategy.blockReason(FunctionCall.of("w6", "function", "async_task_output", "{\"id\":6}"), null));
    }

    @Test
    void resetAndNewUserTurnClearErrorStreak() {
        var strategy = new ErrorStreakStrategy();
        var messages = new ArrayList<Message>();
        messages.add(Message.of(RoleType.USER, "turn 1"));
        for (int i = 1; i <= 5; i++) {
            messages.add(assistantWithToolCall("c" + i, "edit_file", "{\"line\":" + i + "}"));
            messages.add(toolResult("c" + i, "edit_file", "Error: failed " + i));
        }
        assertTrue(strategy.detect(buildRequest(messages), null));
        assertNotNull(strategy.blockReason(FunctionCall.of("c6", "function", "edit_file", "{\"line\":6}"), null));

        strategy.reset();
        assertNull(strategy.blockReason(FunctionCall.of("c6", "function", "edit_file", "{\"line\":6}"), null));

        messages.add(Message.of(RoleType.USER, "turn 2"));
        assertFalse(strategy.detect(buildRequest(messages), null));
        assertNull(strategy.blockReason(FunctionCall.of("c7", "function", "edit_file", "{\"line\":7}"), null));
    }

    private CompletionRequest buildRequest(List<Message> messages) {
        return CompletionRequest.of(messages, List.of(), 0.0, "test-model", "test");
    }

    private Message assistantWithToolCall(String callId, String toolName, String arguments) {
        FunctionCall call = FunctionCall.of(callId, "function", toolName, arguments);
        return Message.of(RoleType.ASSISTANT, null, null, null, List.of(call));
    }

    private Message toolResult(String callId, String toolName, String content) {
        return Message.of(RoleType.TOOL, content, toolName, callId, null);
    }
}
