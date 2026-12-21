package ai.core.llm.providers;

import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.streaming.StreamingCallback;
import com.fasterxml.jackson.core.io.JsonEOFException;
import core.framework.http.HTTPClient;
import core.framework.http.HTTPRequest;
import org.apache.commons.lang3.StringUtils;

import java.io.UncheckedIOException;
import java.util.Objects;

/**
 * Consumes one chat/completions SSE stream into a completion response: chunks are parsed, forwarded
 * to the streaming callback and merged as they arrive. A stream cut short by a proxy restart is
 * reported as an interrupted transport instead of being accepted as a truncated reply.
 */
final class LiteLLMStreamConsumer {
    static boolean hasPartialContent(CompletionResponse response) {
        return response != null && response.choices != null && !response.choices.isEmpty()
                && response.choices.getFirst().message != null;
    }

    private final HTTPClient client;

    LiteLLMStreamConsumer(HTTPClient client) {
        this.client = client;
    }

    CompletionResponse consume(HTTPRequest req, StreamingCallback callback) {
        CompletionResponse response = null;
        boolean done = false;
        try (var eventSource = client.sse(req)) {
            callback.setActiveConnection(eventSource);
            String responseId = null;
            for (var event : eventSource) {
                if (callback.isCancelled()) break;
                var data = event.data();
                callback.onRawData(data);
                if ("[DONE]".equals(data)) {
                    done = true;
                    break;
                }
                var chunk = parseChunk(req.uri, data);
                if (responseId == null && chunk.responseId != null) {
                    responseId = chunk.responseId;
                }
                response = applyChunk(response, chunk, callback);
            }
            if (response != null) {
                response.responseId = responseId;
                // on the server-proxy endpoint the headers belong to our own server (and any ingress in
                // front of it), not to the upstream provider, so they must not be recorded as provider ids
                response.providerRequestId = LLMRetrySupport.isServerProxyEndpoint(req.uri)
                        ? null : ProviderRequestIds.fromHeaders(eventSource.headers);
            }
            if (callback.isCancelled()) return response;
            LiteLLMResponsesBridge.normalizeFinishReason(response);
            requireCompleteStream(req.uri, response, done);
            return response;
        } finally {
            finalizeResponse(response);
        }
    }

    private CompletionResponse applyChunk(CompletionResponse response, CompletionResponse chunk, StreamingCallback callback) {
        if (chunk.usage != null && response != null) {
            response.usage = chunk.usage;
        }
        if (chunk.choices == null || chunk.choices.isEmpty()) {
            return response;
        }
        var choice = chunk.choices.getFirst();
        if (Objects.nonNull(choice.delta) && StringUtils.isNotEmpty(choice.delta.reasoningContent)) {
            callback.onReasoningChunk(choice.delta.reasoningContent);
        }
        if (Objects.nonNull(choice.delta) && StringUtils.isNotEmpty(choice.delta.content)) {
            callback.onChunk(choice.delta.content);
        }
        var merged = response != null ? response : chunk;
        if (response == null) {
            LiteLLMChunkMerger.initializeFinalChoiceMessage(merged);
        }
        LiteLLMChunkMerger.mergeChunkIntoFinalResponse(merged, chunk, callback);
        return merged;
    }

    private CompletionResponse parseChunk(String uri, String data) {
        try {
            return LiteLLMCompletionChunkParser.parse(data);
        } catch (UncheckedIOException e) {
            // core-ng EventSource hands out the last partial line as a regular event when the
            // connection drops mid-frame; report that as an interrupted transport, not as a
            // malformed model reply, so the retry policy and the caller see the real cause
            if (e.getCause() instanceof JsonEOFException) {
                throw LLMRetrySupport.incompleteStream(uri, LLMRetrySupport.isServerProxyEndpoint(uri), "mid-event", e);
            }
            throw e;
        }
    }

    private void requireCompleteStream(String uri, CompletionResponse response, boolean done) {
        if (response == null) {
            throw LLMRetrySupport.incompleteStream(uri, LLMRetrySupport.isServerProxyEndpoint(uri), "before sending any data");
        }
        // a stream without [DONE] and without a finish reason was cut by a proxy restart mid-reply;
        // accepting it would silently truncate the turn
        if (!done && response.choices.getFirst().finishReason == null) {
            throw LLMRetrySupport.incompleteStream(uri, LLMRetrySupport.isServerProxyEndpoint(uri), "before the reply finished");
        }
    }

    private void finalizeResponse(CompletionResponse response) {
        // Sync builders to String fields so partial response is usable on error/cancel
        if (response == null || response.choices == null || response.choices.isEmpty()) return;
        var finalChoice = response.choices.getFirst();
        if (finalChoice.message != null) {
            finalChoice.message.finalizeStreamingFields();
        }
    }
}
