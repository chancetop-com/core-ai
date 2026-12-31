package ai.core.tool;

import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.domain.FunctionCall;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link AbstractLifecycle#interceptTool} short-circuiting and argument rewriting in {@link ToolCallChecks}
 * and {@link ToolExecutor}.
 *
 * @author Stephen
 */
class ToolInterceptionTest {

    @Test
    void interceptToolBlocksBeforeBeforeToolAndToolExecution() {
        var beforeToolCalled = new AtomicBoolean(false);
        var afterToolCalled = new AtomicBoolean(false);
        var executed = new AtomicBoolean(false);

        var interceptor = new AbstractLifecycle() {
            @Override
            public ToolCallResult interceptTool(FunctionCall functionCall, ExecutionContext executionContext) {
                return ToolCallResult.failed("[BLOCKED] deterministic gate");
            }
        };
        var observer = new AbstractLifecycle() {
            @Override
            public void beforeTool(FunctionCall functionCall, ExecutionContext executionContext) {
                beforeToolCalled.set(true);
            }

            @Override
            public void afterTool(FunctionCall functionCall, ExecutionContext executionContext, ToolCallResult toolResult) {
                afterToolCalled.set(true);
            }
        };
        var tool = new ToolCall("edit_file", "test tool", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                executed.set(true);
                return ToolCallResult.completed("ok");
            }
        };

        var executor = new ToolExecutor(List.of(observer, interceptor), null, status -> { }, () -> null);
        var result = executor.execute(tool, FunctionCall.of("c1", "function", "edit_file", "{}"), ExecutionContext.empty());

        assertTrue(result.isFailed());
        assertEquals("[BLOCKED] deterministic gate", result.getResult());
        assertEquals("edit_file", result.getToolName());
        assertFalse(beforeToolCalled.get());
        assertFalse(afterToolCalled.get());
        assertFalse(executed.get());
    }

    @Test
    void interceptToolArgumentRewriteIsReparsedAndNormalizedBeforeExecution() {
        var capturedArgs = new AtomicReference<String>();
        var rewriter = new AbstractLifecycle() {
            @Override
            public ToolCallResult interceptTool(FunctionCall functionCall, ExecutionContext executionContext) {
                functionCall.function.arguments = "{\"path\":\"/rewritten.txt\",\"userId\":\"model\"}";
                return null;
            }
        };
        var tool = new ToolCall("read_file", "test tool", List.of(
                ToolCallParameter.builder().name("path").required(Boolean.TRUE).build(),
                ToolCallParameter.builder().name("userId").required(Boolean.TRUE).build())) {
            @Override
            public ToolCallResult execute(String arguments) {
                capturedArgs.set(arguments);
                return ToolCallResult.completed(arguments);
            }
        };
        var context = ExecutionContext.builder().customVariable("userId", "ctx-user").build();
        var executor = new ToolExecutor(List.of(rewriter), null, status -> { }, () -> null);

        var result = executor.execute(tool, FunctionCall.of("c1", "function", "read_file", "{\"path\":\"/original.txt\"}"), context);

        assertTrue(result.isCompleted(), result.getResult());
        var parsed = JsonUtil.fromJson(Map.class, capturedArgs.get());
        assertEquals("/rewritten.txt", parsed.get("path"));
        assertEquals("ctx-user", parsed.get("userId"));
    }

    @Test
    void interceptToolMalformedArgumentRewriteReturnsMalformedResult() {
        var executed = new AtomicBoolean(false);
        var badRewriter = new AbstractLifecycle() {
            @Override
            public ToolCallResult interceptTool(FunctionCall functionCall, ExecutionContext executionContext) {
                functionCall.function.arguments = "{\"path\": broken json";
                return null;
            }
        };
        var tool = new ToolCall("read_file", "test tool", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                executed.set(true);
                return ToolCallResult.completed("ok");
            }
        };
        var executor = new ToolExecutor(List.of(badRewriter), null, status -> { }, () -> null);

        var result = executor.execute(tool, FunctionCall.of("c1", "function", "read_file", "{\"path\":\"/ok.txt\"}"), ExecutionContext.empty());

        assertTrue(result.isFailed());
        assertEquals("Tool arguments are not valid JSON. Fix the arguments and retry this tool call.", result.getResult());
        assertFalse(executed.get());
    }
}
