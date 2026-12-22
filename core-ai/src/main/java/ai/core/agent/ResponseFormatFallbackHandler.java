package ai.core.agent;

import ai.core.agent.guard.RunHarnessState;
import ai.core.agent.internal.AgentHelper;
import ai.core.llm.ResponseFormatRejection;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.ResponseFormat;
import ai.core.llm.domain.RoleType;
import ai.core.session.GuardedStreamingCallback;
import ai.core.utils.JsonUtil;

import java.util.ArrayList;

/**
 * @author Lim Chen
 */
final class ResponseFormatFallbackHandler {
    static CompletionResponse invoke(Agent agent, CompletionRequest request) {
        var callback = AgentHelper.elseDefaultCallback(agent.getStreamingCallback());
        if (agent.responseFormat == null) {
            return agent.llmProvider.completionStream(request, callback, sc -> agent.lastLLMSpanContext = sc);
        }
        var context = agent.getExecutionContext();
        var state = RunHarnessState.of(context);
        if (state == null) state = RunHarnessState.attach(context);
        var stream = callback instanceof GuardedStreamingCallback guarded ? guarded : new GuardedStreamingCallback(callback);
        stream.beginAttempt();
        if (!state.nativeResponseFormatDegraded()) {
            try {
                return agent.llmProvider.completionStream(request, stream, sc -> agent.lastLLMSpanContext = sc);
            } catch (RuntimeException e) {
                if (stream.receivedOutput() || agent.isCancelled() || !ResponseFormatRejection.matches(e)) throw e;
                state.markNativeResponseFormatDegraded();
            }
        }
        var fallback = withoutFormat(request, agent.responseFormat);
        return agent.llmProvider.completionStream(fallback, stream, sc -> agent.lastLLMSpanContext = sc);
    }

    private static CompletionRequest withoutFormat(CompletionRequest request, ResponseFormat format) {
        var messages = new ArrayList<>(request.messages);
        var instruction = new StringBuilder(256);
        if (!messages.isEmpty() && messages.getFirst().role == RoleType.SYSTEM) {
            instruction.append(messages.removeFirst().getJoinedTextContent()).append("\n\n");
        }
        instruction.append("Return only JSON. Do not include commentary or Markdown.");
        if (format.jsonSchema != null && format.jsonSchema.schema != null) {
            instruction.append("\nFollow this JSON schema:\n").append(JsonUtil.toJson(format.jsonSchema.schema));
        }
        messages.addFirst(Message.of(RoleType.SYSTEM, instruction.toString()));
        var copy = request.withMessages(messages);
        copy.responseFormat = null;
        return copy;
    }

    private ResponseFormatFallbackHandler() {
    }
}
