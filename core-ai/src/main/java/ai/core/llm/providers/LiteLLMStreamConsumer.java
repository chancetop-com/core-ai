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
                if (response == null) {
                    response = startResponse(chunk, callback);
                } else {
                    mergeChunk(response, chunk, callback);
                }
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

    /** First chunk that carries choices: it becomes the response every later chunk is merged into. */
    private CompletionResponse startResponse(CompletionResponse chunk, StreamingCallback callback) {
        if (chunk.choices == null || chunk.choices.isEmpty()) {
            return null;
        }
        forwardDelta(chunk, callback);
        LiteLLMChunkMerger.initializeFinalChoiceMessage(chunk);
        LiteLLMChunkMerger.mergeChunkIntoFinalResponse(chunk, chunk, callback);
        return chunk;
    }

    /**
     * Merges one later chunk into the response built so far: usage-only chunks only refresh the usage,
     * the others forward their delta and stitch it into the merged message.
     */
    private void mergeChunk(CompletionResponse response, CompletionResponse chunk, StreamingCallback callback) {
        if (chunk.usage != null) {
            response.usage = chunk.usage;
        }
        if (chunk.choices == null || chunk.choices.isEmpty()) {
            return;
        }
        forwardDelta(chunk, callback);
        LiteLLMChunkMerger.mergeChunkIntoFinalResponse(response, chunk, callback);
    }

    private void forwardDelta(CompletionResponse chunk, StreamingCallback callback) {
        var delta = chunk.choices.getFirst().delta;
        if (Objects.nonNull(delta) && StringUtils.isNotEmpty(delta.reasoningContent)) {
            callback.onReasoningChunk(delta.reasoningContent);
        }
        if (Objects.nonNull(delta) && StringUtils.isNotEmpty(delta.content)) {
            callback.onChunk(delta.content);
        }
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
