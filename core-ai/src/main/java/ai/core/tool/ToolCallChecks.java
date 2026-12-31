package ai.core.tool;

import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.domain.FunctionCall;
import ai.core.session.ToolCallDeniedException;

import java.util.List;

/**
 * Runs the checks that come before a tool call and returns null when the call may run. A refused call ends the run of the
 * session's own agent, because the user is there and says what to do next. A subagent cannot be told anything, so for it
 * the refusal becomes the result of the call and it goes on with the rest of its task, unless it was cancelled itself.
 *
 * @author xander
 */
final class ToolCallChecks {
    private static final String GO_ON = ". The call did not run. Do not repeat it and do not reach the same effect another way. "
            + "Go on with the steps that do not need it, and say in your final answer what was left out and why.";
    private static final String NOBODY_THERE = " Nobody is answering at the moment, so avoid other calls that need approval and finish with what you have.";

    static ToolCallResult refusal(FunctionCall call, List<AbstractLifecycle> lifecycles, ExecutionContext context) {
        for (var lifecycle : lifecycles) {
            var intercepted = lifecycle.interceptTool(call, context);
            if (intercepted != null) {
                if (intercepted.getToolName() == null && call.function != null) {
                    intercepted.withToolName(call.function.name);
                }
                return intercepted;
            }
        }
        try {
            lifecycles.forEach(lifecycle -> lifecycle.beforeTool(call, context));
            return null;
        } catch (ToolCallDeniedException e) {
            if (!context.isSubagent() || e.reason() == ToolCallDeniedException.Reason.CANCELLED) throw e;
            var advice = e.reason() == ToolCallDeniedException.Reason.UNANSWERED ? GO_ON + NOBODY_THERE : GO_ON;
            return ToolCallResult.failed(e.getMessage() + advice).withToolName(call.function.name);
        }
    }

    private ToolCallChecks() {
    }
}
