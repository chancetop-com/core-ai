package ai.core.agent;

import ai.core.agent.guard.RunHarnessState;
import ai.core.agent.internal.AgentHelper;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.ResponseFormat;
import ai.core.llm.domain.RoleType;
import ai.core.session.GuardedStreamingCallback;
import ai.core.utils.JsonUtil;

import java.util.ArrayList;
import java.util.regex.Pattern;

/**
 * @author Lim Chen
 */
final class ResponseFormatFallbackHandler {
    private static final Pattern STATUS = Pattern.compile("(?i)(?:^|http(?:/\\d(?:\\.\\d)?)?\\s*|status(?:_?code)?[\\s:=]+)(400|422)\\b");
    private static final Pattern SUBJECT = Pattern.compile("(?i)response[_ ]format|json_object|json_schema|structured outputs?");
    private static final Pattern CAPABILITY = Pattern.compile("(?i)not (?:supported|allowed|available|compatible|permitted)|unsupported|"
        + "does not support|cannot (?:be used|combine|use)|incompatible|only supports|not support|mutually exclusive");
    private static final Pattern INVALID_SCHEMA = Pattern.compile("(?i)invalid (?:json )?schema|schema validation|invalid_json_schema|schema is invalid");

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
                if (stream.receivedOutput() || agent.isCancelled() || !rejected(e)) throw e;
                state.markNativeResponseFormatDegraded();
            }
        }
        var fallback = withoutFormat(request, agent.responseFormat);
        return agent.llmProvider.completionStream(fallback, stream, sc -> agent.lastLLMSpanContext = sc);
    }

    private static boolean rejected(Throwable error) {
        for (var cause = error; cause != null; cause = cause.getCause()) {
            var message = cause.getMessage();
            if (message != null && STATUS.matcher(message).find()) {
                return SUBJECT.matcher(message).find() && CAPABILITY.matcher(message).find() && !INVALID_SCHEMA.matcher(message).find();
            }
        }
        return false;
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
