package ai.core.llm.providers;

import ai.core.agent.CancelReason;
import ai.core.agent.CancellationException;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.io.JsonEOFException;
import core.framework.http.HTTPClient;
import core.framework.http.HTTPRequest;
import core.framework.util.Strings;

import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One request over the /responses SSE transport, shared by every provider that speaks it.
 *
 * @author stephen
 */
final class ResponsesStream {
    static Result read(HTTPClient client, HTTPRequest req, StreamingCallback callback) {
        var state = new LiteLLMResponsesStreamState();
        String providerRequestId;
        try (var eventSource = client.sse(req)) {
            callback.setActiveConnection(eventSource);
            providerRequestId = LLMRetrySupport.isServerEndpoint(req.uri)
                    ? null : ProviderRequestIds.fromHeaders(eventSource.headers);
            for (var event : eventSource) {
                if (callback.isCancelled()) break;
                for (var payload : LiteLLMResponsesStreamState.responsePayloads(event.data())) {
                    state.accept(parsePayload(req.uri, payload), callback);
                }
            }
        } finally {
            state.finalizeResponse();
        }
        var response = state.response();
        response.providerRequestId = providerRequestId;
        return new Result(response, state.terminated(), state.reasoningItems());
    }

    /** Ends a cancelled turn with whatever arrived before the cancellation. */
    static CompletionResponse cancelled(CompletionResponse response, StreamingCallback callback) {
        if (!hasPartialContent(response)) {
            // cancelled before any content arrived — signal cancellation instead of a null response
            throw new CancellationException(CancelReason.USER_CANCELLED);
        }
        var choice = response.choices.getFirst();
        choice.message.content += "\n\n[interrupted]";
        choice.finishReason = FinishReason.STOP;
        // flush partial reasoning to listeners (e.g. server chat history) before the
        // turn unwinds; onComplete drains the async wrapper so the buffer write lands
        // before TurnCompleteEvent is dispatched
        if (!Strings.isBlank(choice.message.reasoningContent)) {
            callback.onReasoningComplete(choice.message.reasoningContent);
        }
        callback.onComplete();
        return response;
    }

    static CompletionResponse completed(CompletionResponse response, StreamingCallback callback) {
        var message = response.choices.getFirst().message;
        if (!Strings.isBlank(message.reasoningContent)) {
            callback.onReasoningComplete(message.reasoningContent);
        }
        if (message.toolCalls != null && !message.toolCalls.isEmpty()) {
            message.toolCalls.removeIf(Objects::isNull);
            callback.onToolComplete(message.toolCalls);
        }
        callback.onComplete();
        return response;
    }

    private static Map<?, ?> parsePayload(String uri, String payload) {
        try {
            return JsonUtil.fromJson(Map.class, payload);
        } catch (UncheckedIOException e) {
            if (e.getCause() instanceof JsonEOFException) {
                throw LLMRetrySupport.incompleteStream(uri, LLMRetrySupport.isServerEndpoint(uri), "mid-event", e);
            }
            throw e;
        }
    }

    private static boolean hasPartialContent(CompletionResponse response) {
        if (response == null || response.choices == null || response.choices.isEmpty()) return false;
        var message = response.choices.getFirst().message;
        return message != null && (!Strings.isBlank(message.content) || !Strings.isBlank(message.reasoningContent));
    }

    private ResponsesStream() {
    }

    /**
     * @param terminated     the endpoint announced the end of the response; without it the connection was cut
     * @param reasoningItems reasoning the endpoint returned encrypted, to be sent back with the tool results
     */
    record Result(CompletionResponse response, boolean terminated, List<Map<String, Object>> reasoningItems) {
    }
}
