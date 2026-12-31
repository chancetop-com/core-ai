package ai.core.agent.doomloop;

import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepetitiveCallStrategyTest {
    private static final String WAIT_TIMEOUT_TEXT =
            "WAIT_TIMEOUT: task t1 is still running after 300000ms (the task itself was not cancelled).";
    // failed tool results are rendered by ToolCallResult.toResultForLLM() as "Error: " + reason
    private static final String WAIT_TIMEOUT_AS_TOOL_MESSAGE = "Error: " + WAIT_TIMEOUT_TEXT;

    private RepetitiveCallStrategy strategy;

    @BeforeEach
    void setUp() {
        strategy = new RepetitiveCallStrategy(6, 3);
    }

    @Test
    void noDetectionWhenBelowThreshold() {
        var messages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "do something"),
                assistantWithToolCall("c1", "read_file", "{\"path\":\"/a.txt\"}"),
                toolResult("c1", "read_file", "content"),
                assistantWithToolCall("c2", "read_file", "{\"path\":\"/a.txt\"}"),
                toolResult("c2", "read_file", "content")
        ));

        assertFalse(strategy.detect(buildRequest(messages), null));
    }

    @Test
    void detectConsecutiveRepeat() {
        var messages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "do something"),
                assistantWithToolCall("c1", "edit_file", "{\"path\":\"/a.txt\",\"content\":\"x\"}"),
                toolResult("c1", "edit_file", "done"),
                assistantWithToolCall("c2", "edit_file", "{\"path\":\"/a.txt\",\"content\":\"x\"}"),
                toolResult("c2", "edit_file", "done"),
                assistantWithToolCall("c3", "edit_file", "{\"path\":\"/a.txt\",\"content\":\"x\"}"),
                toolResult("c3", "edit_file", "done")
        ));

        assertTrue(strategy.detect(buildRequest(messages), null));
        assertTrue(strategy.warningMessage().contains("doom loop"));
        assertTrue(strategy.warningMessage().contains("edit_file"));
        assertTrue(strategy.warningMessage().contains("3 times consecutively"));
    }

    @Test
    void noFalsePositiveWithDifferentArguments() {
        var messages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "do something"),
                assistantWithToolCall("c1", "read_file", "{\"path\":\"/a.txt\"}"),
                toolResult("c1", "read_file", "content1"),
                assistantWithToolCall("c2", "read_file", "{\"path\":\"/b.txt\"}"),
                toolResult("c2", "read_file", "content2"),
                assistantWithToolCall("c3", "read_file", "{\"path\":\"/c.txt\"}"),
                toolResult("c3", "read_file", "content3")
        ));

        assertFalse(strategy.detect(buildRequest(messages), null));
    }

    @Test
    void detectCyclicPattern() {
        var messages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "do something"),
                assistantWithToolCall("c1", "read_file", "{\"path\":\"/a.txt\"}"),
                toolResult("c1", "read_file", "content"),
                assistantWithToolCall("c2", "edit_file", "{\"path\":\"/a.txt\",\"content\":\"x\"}"),
                toolResult("c2", "edit_file", "done"),
                assistantWithToolCall("c3", "read_file", "{\"path\":\"/a.txt\"}"),
                toolResult("c3", "read_file", "content"),
                assistantWithToolCall("c4", "edit_file", "{\"path\":\"/a.txt\",\"content\":\"x\"}"),
                toolResult("c4", "edit_file", "done")
        ));

        assertTrue(strategy.detect(buildRequest(messages), null));
        assertTrue(strategy.warningMessage().contains("cyclic doom loop"));
        assertTrue(strategy.warningMessage().contains("pattern of length 2"));
    }

    @Test
    void recoveryAfterDiverseActions() {
        var messages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "do something"),
                assistantWithToolCall("c1", "edit_file", "{\"path\":\"/a.txt\"}"),
                toolResult("c1", "edit_file", "done"),
                assistantWithToolCall("c2", "edit_file", "{\"path\":\"/a.txt\"}"),
                toolResult("c2", "edit_file", "done"),
                assistantWithToolCall("c3", "read_file", "{\"path\":\"/b.txt\"}"),
                toolResult("c3", "read_file", "content")
        ));

        assertFalse(strategy.detect(buildRequest(messages), null));
    }

    @Test
    void windowSizeLimitsExtraction() {
        var smallStrategy = new RepetitiveCallStrategy(3, 3);

        var messages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "do something"),
                assistantWithToolCall("c1", "edit_file", "{\"a\":1}"),
                toolResult("c1", "edit_file", "done"),
                assistantWithToolCall("c2", "read_file", "{\"b\":2}"),
                toolResult("c2", "read_file", "content"),
                assistantWithToolCall("c3", "edit_file", "{\"a\":1}"),
                toolResult("c3", "edit_file", "done"),
                assistantWithToolCall("c4", "edit_file", "{\"a\":1}"),
                toolResult("c4", "edit_file", "done")
        ));

        // Window of 3: sees [read_file, edit_file, edit_file] - only 2 consecutive
        assertFalse(smallStrategy.detect(buildRequest(messages), null));
    }

    @Test
    void emptyMessagesReturnsFalse() {
        assertFalse(strategy.detect(buildRequest(new ArrayList<>()), null));
    }

    @Test
    void waitTimeoutsAreNotCountedAsRepeats() {
        var waitArgs = "{\"action\":\"wait\",\"task_id\":\"t1\",\"timeout_ms\":300000}";
        var messages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "run the backfill and wait for it"),
                assistantWithToolCall("c1", "async_task_output", waitArgs),
                toolResult("c1", "async_task_output", WAIT_TIMEOUT_TEXT),
                assistantWithToolCall("c2", "async_task_output", waitArgs),
                toolResult("c2", "async_task_output", WAIT_TIMEOUT_TEXT),
                assistantWithToolCall("c3", "async_task_output", waitArgs),
                toolResult("c3", "async_task_output", WAIT_TIMEOUT_TEXT),
                assistantWithToolCall("c4", "async_task_output", waitArgs),
                toolResult("c4", "async_task_output", WAIT_TIMEOUT_TEXT)
        ));

        assertFalse(strategy.detect(buildRequest(messages), null));
    }

    @Test
    void waitTimeoutsRenderedAsFailedToolResultsAreNotCountedAsRepeats() {
        var waitArgs = "{\"action\":\"wait\",\"task_id\":\"t1\",\"timeout_ms\":300000}";
        var messages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "run the backfill and wait for it"),
                assistantWithToolCall("c1", "async_task_output", waitArgs),
                toolResult("c1", "async_task_output", WAIT_TIMEOUT_AS_TOOL_MESSAGE),
                assistantWithToolCall("c2", "async_task_output", waitArgs),
                toolResult("c2", "async_task_output", WAIT_TIMEOUT_AS_TOOL_MESSAGE),
                assistantWithToolCall("c3", "async_task_output", waitArgs),
                toolResult("c3", "async_task_output", WAIT_TIMEOUT_AS_TOOL_MESSAGE),
                assistantWithToolCall("c4", "async_task_output", waitArgs),
                toolResult("c4", "async_task_output", WAIT_TIMEOUT_AS_TOOL_MESSAGE)
        ));

        assertFalse(strategy.detect(buildRequest(messages), null));
    }

    @Test
    void waitTimeoutWithAppendedWarningStillNotCounted() {
        var waitArgs = "{\"action\":\"wait\",\"task_id\":\"t1\"}";
        var messages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "run the backfill and wait for it"),
                assistantWithToolCall("c1", "async_task_output", waitArgs),
                toolResult("c1", "async_task_output", WAIT_TIMEOUT_AS_TOOL_MESSAGE + "\n[SYSTEM WARNING] something"),
                assistantWithToolCall("c2", "async_task_output", waitArgs),
                toolResult("c2", "async_task_output", WAIT_TIMEOUT_AS_TOOL_MESSAGE),
                assistantWithToolCall("c3", "async_task_output", waitArgs),
                toolResult("c3", "async_task_output", WAIT_TIMEOUT_AS_TOOL_MESSAGE)
        ));

        assertFalse(strategy.detect(buildRequest(messages), null));
    }

    @Test
    void repeatsAfterWaitTimeoutStillDetected() {
        var messages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "run the backfill and wait for it"),
                assistantWithToolCall("c1", "async_task_output", "{\"action\":\"wait\",\"task_id\":\"t1\"}"),
                toolResult("c1", "async_task_output", WAIT_TIMEOUT_TEXT),
                assistantWithToolCall("c2", "edit_file", "{\"path\":\"/a.txt\",\"content\":\"x\"}"),
                toolResult("c2", "edit_file", "done"),
                assistantWithToolCall("c3", "edit_file", "{\"path\":\"/a.txt\",\"content\":\"x\"}"),
                toolResult("c3", "edit_file", "done"),
                assistantWithToolCall("c4", "edit_file", "{\"path\":\"/a.txt\",\"content\":\"x\"}"),
                toolResult("c4", "edit_file", "done")
        ));

        assertTrue(strategy.detect(buildRequest(messages), null));
        assertTrue(strategy.warningMessage().contains("edit_file"));
    }

    @Test
    void pollLoopWithSameArgumentsStillDetected() {
        var pollArgs = "{\"action\":\"poll\",\"task_id\":\"t1\"}";
        var messages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "run the backfill"),
                assistantWithToolCall("c1", "async_task_output", pollArgs),
                toolResult("c1", "async_task_output", "task t1 running, progress={\"done\":1}"),
                assistantWithToolCall("c2", "async_task_output", pollArgs),
                toolResult("c2", "async_task_output", "task t1 running, progress={\"done\":1}"),
                assistantWithToolCall("c3", "async_task_output", pollArgs),
                toolResult("c3", "async_task_output", "task t1 running, progress={\"done\":1}")
        ));

        assertTrue(strategy.detect(buildRequest(messages), null));
    }

    @Test
    void defaultWindowDetectsThreeStepCyclicPattern() {
        var defaultStrategy = new RepetitiveCallStrategy();
        var messages = new ArrayList<>(List.of(
                Message.of(RoleType.USER, "fix bug"),
                assistantWithToolCall("c1", "read_file", "{\"path\":\"/a.txt\"}"),
                toolResult("c1", "read_file", "content"),
                assistantWithToolCall("c2", "edit_file", "{\"path\":\"/a.txt\",\"content\":\"x\"}"),
                toolResult("c2", "edit_file", "done"),
                assistantWithToolCall("c3", "run_bash_command", "{\"command\":\"test\"}"),
                toolResult("c3", "run_bash_command", "failed"),
                assistantWithToolCall("c4", "read_file", "{\"path\":\"/a.txt\"}"),
                toolResult("c4", "read_file", "content"),
                assistantWithToolCall("c5", "edit_file", "{\"path\":\"/a.txt\",\"content\":\"x\"}"),
                toolResult("c5", "edit_file", "done"),
                assistantWithToolCall("c6", "run_bash_command", "{\"command\":\"test\"}"),
                toolResult("c6", "run_bash_command", "failed")
        ));

        assertTrue(defaultStrategy.detect(buildRequest(messages), null));
        assertTrue(defaultStrategy.warningMessage().contains("pattern of length 3"));
    }

    @Test
    void escalatesFromWarnAtThreeToBlockAtFiveAndResetsOnStreakBreak() {
        var defaultStrategy = new RepetitiveCallStrategy();
        var messages = new ArrayList<Message>();
        messages.add(Message.of(RoleType.USER, "loop"));
        for (int i = 1; i <= 3; i++) {
            messages.add(assistantWithToolCall("c" + i, "edit_file", "{\"a\":1,\"b\":2}"));
            messages.add(toolResult("c" + i, "edit_file", "done"));
        }
        assertTrue(defaultStrategy.detect(buildRequest(messages), null));
        assertNull(defaultStrategy.blockReason(FunctionCall.of("c4", "function", "edit_file", "{\"b\": 2, \"a\": 1}"), null));

        for (int i = 4; i <= 5; i++) {
            messages.add(assistantWithToolCall("c" + i, "edit_file", "{\"b\": 2, \"a\": 1}"));
            messages.add(toolResult("c" + i, "edit_file", "done"));
        }
        assertTrue(defaultStrategy.detect(buildRequest(messages), null));

        var blocked = defaultStrategy.blockReason(FunctionCall.of("c6", "function", "edit_file", "{\"a\":1,\"b\":2}"), null);
        assertNotNull(blocked);
        assertTrue(blocked.contains("[DOOM_LOOP_BLOCKED]"));
        assertNull(defaultStrategy.blockReason(FunctionCall.of("c6", "function", "read_file", "{\"path\":\"/a.txt\"}"), null));

        defaultStrategy.afterTool(FunctionCall.of("c6", "function", "read_file", "{\"path\":\"/a.txt\"}"), null, ToolCallResult.completed("ok"));
        assertNull(defaultStrategy.blockReason(FunctionCall.of("c7", "function", "edit_file", "{\"a\":1,\"b\":2}"), null));

        assertTrue(defaultStrategy.detect(buildRequest(messages), null));
        assertNotNull(defaultStrategy.blockReason(FunctionCall.of("c8", "function", "edit_file", "{\"a\":1,\"b\":2}"), null));
        defaultStrategy.reset();
        assertNull(defaultStrategy.blockReason(FunctionCall.of("c9", "function", "edit_file", "{\"a\":1,\"b\":2}"), null));
    }

    @Test
    void blocksCyclicLoopAfterThreeRepeatsAndAllowsDifferentTool() {
        var defaultStrategy = new RepetitiveCallStrategy();
        var messages = new ArrayList<Message>();
        messages.add(Message.of(RoleType.USER, "cycle"));
        for (int r = 0; r < 3; r++) {
            messages.add(assistantWithToolCall("a" + r, "read_file", "{\"path\":\"/a.txt\"}"));
            messages.add(toolResult("a" + r, "read_file", "data"));
            messages.add(assistantWithToolCall("b" + r, "edit_file", "{\"path\":\"/a.txt\"}"));
            messages.add(toolResult("b" + r, "edit_file", "ok"));
        }

        assertTrue(defaultStrategy.detect(buildRequest(messages), null));
        var blocked = defaultStrategy.blockReason(FunctionCall.of("a3", "function", "read_file", "{\"path\":\"/a.txt\"}"), null);
        assertNotNull(blocked);
        assertTrue(blocked.contains("[DOOM_LOOP_BLOCKED]"));
        assertNull(defaultStrategy.blockReason(FunctionCall.of("d1", "function", "grep_file", "{\"pattern\":\"foo\"}"), null));
    }

    @Test
    void newUserTurnResetsHistoryScan() {
        var defaultStrategy = new RepetitiveCallStrategy();
        var messages = new ArrayList<Message>();
        messages.add(Message.of(RoleType.USER, "turn 1"));
        for (int i = 1; i <= 5; i++) {
            messages.add(assistantWithToolCall("c" + i, "edit_file", "{\"a\":1}"));
            messages.add(toolResult("c" + i, "edit_file", "done"));
        }
        messages.add(Message.of(RoleType.USER, "turn 2"));

        assertFalse(defaultStrategy.detect(buildRequest(messages), null));
        assertNull(defaultStrategy.blockReason(FunctionCall.of("c6", "function", "edit_file", "{\"a\":1}"), null));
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
