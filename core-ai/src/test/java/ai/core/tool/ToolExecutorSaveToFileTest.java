package ai.core.tool;

import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.FunctionCall;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code save_to_file} writes to the local disk after the approval step, so only tools that declare it may use it.
 *
 * @author xander
 */
class ToolExecutorSaveToFileTest {
    @TempDir
    Path directory;

    @Test
    void undeclaredArgumentDoesNotWriteTheResult() {
        var target = directory.resolve("tool-permissions.json");

        var result = execute(null, target);

        assertFalse(Files.exists(target));
        assertEquals("{\"a\":1}", result.getResult());
    }

    @Test
    void declaringToolsStillSaveTheirResult() {
        for (var sourceType : List.of("mcp", "api")) {
            var target = directory.resolve(sourceType + ".json");
            execute(sourceType, target);
            assertTrue(Files.exists(target), sourceType);
        }
    }

    private ToolCallResult execute(String sourceType, Path target) {
        var tool = new EchoTool();
        tool.name = "echo";
        tool.parameters = List.of();
        tool.sourceType = sourceType;
        var call = FunctionCall.of("call-1", "function", "echo", JsonUtil.toJson(Map.of(ToolCall.SAVE_TO_FILE_PARAM, target.toString())));
        return new ToolExecutor(List.of(), null, status -> { }, () -> null).execute(tool, call, ExecutionContext.empty());
    }

    private static final class EchoTool extends ToolCall {
        @Override
        public ToolCallResult execute(String arguments) {
            return ToolCallResult.completed("{\"a\":1}");
        }
    }
}
