package ai.core.tool.tools;

import ai.core.agent.ExecutionContext;
import ai.core.agent.PendingUserInputQueue;
import ai.core.agent.subagent.SubagentThread;
import ai.core.session.SessionRuntimeLimits;
import ai.core.tool.ToolCallResult;

/**
 * Delivers mid-flight steering messages to a running subagent via its pending user input queue.
 *
 * @author Stephen
 */
final class SubagentSteering {
    static PendingUserInputQueue newQueue() {
        return new PendingUserInputQueue(SessionRuntimeLimits.current().maxQueuedMessages);
    }

    static void close(ExecutionContext subContext) {
        if (subContext == null) return;
        var queue = subContext.getPendingUserInput();
        subContext.setPendingUserInput(null);
        if (queue != null) {
            queue.closeAndDrain();
        }
    }

    static ToolCallResult handleRunning(SubagentThread thread, String prompt, String requestedModel, boolean steer) {
        if (!steer) {
            return ToolCallResult.failed("subagent " + thread.taskId()
                    + " is still running; pass steer=true to deliver instructions to its next turn, "
                    + "wait for its task-notification before continuing it, or cancel it with async_task_output");
        }
        if (prompt == null || prompt.isBlank()) {
            return ToolCallResult.failed("prompt is required to steer running subagent '" + thread.taskId() + "'");
        }
        if (requestedModel != null && !requestedModel.isBlank() && !requestedModel.trim().equals(thread.model())) {
            return ToolCallResult.failed("Cannot switch model while subagent '" + thread.taskId()
                    + "' is still running; wait for it to finish before switching models.");
        }
        var agent = thread.agent();
        if (agent == null) {
            return stillRunningFailure(thread.taskId());
        }
        var queue = agent.getExecutionContext().getPendingUserInput();
        if (queue == null || !queue.offer(prompt, null, null)) {
            return stillRunningFailure(thread.taskId());
        }
        return ToolCallResult.completed("[SUBAGENT_STEERED] Delivered steering message to running subagent '"
                + thread.taskId() + "'. It will incorporate your instructions on its next turn.");
    }

    private static ToolCallResult stillRunningFailure(String taskId) {
        return ToolCallResult.failed("subagent " + taskId
                + " is still running; wait for its task-notification before continuing it, or cancel it with async_task_output");
    }

    private SubagentSteering() {
    }
}
