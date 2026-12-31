package ai.core.agent.doomloop;

import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.FunctionCall;
import ai.core.tool.ToolCallResult;

public interface DoomLoopStrategy {
    boolean detect(CompletionRequest request, ExecutionContext context);

    String warningMessage();

    default String blockReason(FunctionCall call, ExecutionContext context) {
        return null;
    }

    default void afterTool(FunctionCall call, ExecutionContext context, ToolCallResult result) {
    }

    default void reset() {
    }
}
