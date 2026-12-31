package ai.core.agent.doomloop;

import ai.core.agent.Agent;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end agent tests for doom-loop warning injection, circuit-breaker blocking, and recovery.
 *
 * @author Stephen
 */
class DoomLoopAgentTest {
    private static CompletionResponse textResponse(String content) {
        return CompletionResponse.of(
                List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, content))),
                new Usage(5, 5, 10));
    }

    private static CompletionResponse toolCallResponse(String callId, String toolName, String arguments) {
        var call = FunctionCall.of(callId, "function", toolName, arguments);
        var message = Message.of(RoleType.ASSISTANT, "", null, null, List.of(call));
        return CompletionResponse.of(List.of(Choice.of(FinishReason.TOOL_CALLS, message)), new Usage(5, 5, 10));
    }

    @Test
    void stubbornRepetitiveModelGetsWarnedThenBlockedAndRecoversOnSwitch() {
        var repeatCount = new AtomicInteger();
        var fallbackCount = new AtomicInteger();
        var repeatTool = new ToolCall("edit_file", "edit tool", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                repeatCount.incrementAndGet();
                return ToolCallResult.completed("no change");
            }
        };
        var fallbackTool = new ToolCall("read_file", "read tool", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                fallbackCount.incrementAndGet();
                return ToolCallResult.completed("file contents");
            }
        };

        var provider = new MockLLMProvider();
        provider.addResponses(
                toolCallResponse("c1", "edit_file", "{\"a\":1,\"b\":2}"),
                toolCallResponse("c2", "edit_file", "{\"b\": 2, \"a\": 1}"),
                toolCallResponse("c3", "edit_file", "{\"a\": 1, \"b\": 2}"),
                toolCallResponse("c4", "edit_file", "{\"b\":2,\"a\":1}"),
                toolCallResponse("c5", "edit_file", "{\"a\":1,\"b\":2}"),
                toolCallResponse("c6", "edit_file", "{\"b\": 2, \"a\": 1}"),
                toolCallResponse("c7", "read_file", "{\"path\":\"/a.txt\"}"),
                textResponse("recovered after switching tools"));

        var agent = Agent.builder()
                .name("doom-repeat-agent")
                .systemPrompt("test")
                .llmProvider(provider)
                .toolCalls(List.of(repeatTool, fallbackTool))
                .compression(false)
                .build();

        var output = agent.run("fix the file");

        assertEquals("recovered after switching tools", output);
        assertEquals(5, repeatCount.get());
        assertEquals(1, fallbackCount.get());

        var toolMessages = agent.getMessages().stream()
                .filter(m -> m.role == RoleType.TOOL)
                .toList();
        assertTrue(toolMessages.stream().anyMatch(m -> m.getTextContent().contains("[SYSTEM WARNING]")));
        assertTrue(toolMessages.stream().anyMatch(m -> m.getTextContent().contains("[DOOM_LOOP_BLOCKED]")));
    }

    @Test
    void stubbornErrorStreakModelGetsWarnedThenBlockedAndRecoversOnSwitch() {
        var failCount = new AtomicInteger();
        var fallbackCount = new AtomicInteger();
        var failingTool = new ToolCall("run_bash_command", "bash tool", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                failCount.incrementAndGet();
                return ToolCallResult.failed("command exited with 1");
            }
        };
        var fallbackTool = new ToolCall("read_file", "read tool", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                fallbackCount.incrementAndGet();
                return ToolCallResult.completed("logs inspected");
            }
        };

        var provider = new MockLLMProvider();
        provider.addResponses(
                toolCallResponse("c1", "run_bash_command", "{\"command\":\"try 1\"}"),
                toolCallResponse("c2", "run_bash_command", "{\"command\":\"try 2\"}"),
                toolCallResponse("c3", "run_bash_command", "{\"command\":\"try 3\"}"),
                toolCallResponse("c4", "run_bash_command", "{\"command\":\"try 4\"}"),
                toolCallResponse("c5", "run_bash_command", "{\"command\":\"try 5\"}"),
                toolCallResponse("c6", "run_bash_command", "{\"command\":\"try 6\"}"),
                toolCallResponse("c7", "read_file", "{\"path\":\"/build.log\"}"),
                textResponse("switched to reading logs"),
                toolCallResponse("c8", "run_bash_command", "{\"command\":\"new turn try\"}"),
                textResponse("fresh turn allowed"));

        var agent = Agent.builder()
                .name("doom-error-agent")
                .systemPrompt("test")
                .llmProvider(provider)
                .toolCalls(List.of(failingTool, fallbackTool))
                .compression(false)
                .build();

        var firstOutput = agent.run("run build");
        assertEquals("switched to reading logs", firstOutput);
        assertEquals(5, failCount.get());
        assertEquals(1, fallbackCount.get());

        var secondOutput = agent.run("try again");
        assertEquals("fresh turn allowed", secondOutput);
        assertEquals(6, failCount.get());
    }
}
