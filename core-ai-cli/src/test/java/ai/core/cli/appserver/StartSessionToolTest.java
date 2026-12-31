package ai.core.cli.appserver;

import ai.core.agent.ExecutionContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class StartSessionToolTest {
    private static ExecutionContext context() {
        return ExecutionContext.builder().sessionId("cli-current").build();
    }

    @Test
    void rejectsMissingPrompt() {
        var tool = StartSessionTool.create(null);

        var result = tool.execute("{}", context());

        assertTrue(result.isFailed());
        assertTrue(result.getResult().contains("prompt is required"));
    }

    @Test
    void requiresExecutionContext() {
        var tool = StartSessionTool.create(null);

        var result = tool.execute("""
                {"prompt":"go"}
                """);

        assertTrue(result.isFailed());
        assertTrue(result.getResult().contains("requires execution context"));
    }
}
