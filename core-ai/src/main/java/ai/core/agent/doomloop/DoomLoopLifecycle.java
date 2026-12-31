package ai.core.agent.doomloop;

import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.RoleType;
import ai.core.tool.ToolCallResult;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Coordinates doom-loop warning injection and circuit-breaker interception across agent turns.
 *
 * @author Stephen
 */
public class DoomLoopLifecycle extends AbstractLifecycle {
    private final List<DoomLoopStrategy> strategies;

    public DoomLoopLifecycle(List<DoomLoopStrategy> strategies) {
        this.strategies = new ArrayList<>(strategies);
    }

    @Override
    public boolean inheritInSubagent() {
        return false;
    }

    @Override
    public void beforeAgentRun(AtomicReference<String> query, ExecutionContext executionContext) {
        for (var strategy : strategies) {
            strategy.reset();
        }
    }

    @Override
    public void beforeModel(CompletionRequest request, ExecutionContext context) {
        if (request == null || request.messages == null || request.messages.isEmpty()) return;

        for (var strategy : strategies) {
            if (strategy.detect(request, context)) {
                appendWarning(request, strategy.warningMessage());
            }
        }
    }

    @Override
    public ToolCallResult interceptTool(FunctionCall functionCall, ExecutionContext executionContext) {
        if (functionCall == null || functionCall.function == null) return null;
        for (var strategy : strategies) {
            var reason = strategy.blockReason(functionCall, executionContext);
            if (reason != null && !reason.isBlank()) {
                return ToolCallResult.failed(reason).withToolName(functionCall.function.name);
            }
        }
        return null;
    }

    @Override
    public void afterTool(FunctionCall functionCall, ExecutionContext executionContext, ToolCallResult toolResult) {
        for (var strategy : strategies) {
            strategy.afterTool(functionCall, executionContext, toolResult);
        }
    }

    void appendWarning(CompletionRequest request, String warning) {
        if (warning == null || warning.isEmpty()) return;
        for (int i = request.messages.size() - 1; i >= 0; i--) {
            var msg = request.messages.get(i);
            if (RoleType.TOOL.equals(msg.role)) {
                var currentText = msg.getTextContent();
                if (currentText != null && currentText.contains(warning)) return;
                var updatedText = currentText == null || currentText.isEmpty()
                        ? warning
                        : String.join("\n", currentText, warning);
                msg.content = withUpdatedTextContent(msg.content, updatedText);
                return;
            }
        }
    }

    private List<Content> withUpdatedTextContent(List<Content> existing, String updatedText) {
        if (existing == null || existing.isEmpty()) {
            return List.of(Content.of(updatedText));
        }
        var updated = new ArrayList<Content>(existing.size() + 1);
        boolean replaced = false;
        for (var part : existing) {
            if (!replaced && part != null && part.type == Content.ContentType.TEXT) {
                updated.add(Content.of(updatedText));
                replaced = true;
            } else {
                updated.add(part);
            }
        }
        if (!replaced) {
            updated.add(Content.of(updatedText));
        }
        return List.copyOf(updated);
    }
}
