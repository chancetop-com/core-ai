package ai.core.llm.providers;

import ai.core.agent.CancelReason;
import ai.core.agent.CancellationException;
import ai.core.llm.streaming.DefaultStreamingCallback;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.document.Embedding;
import ai.core.internal.http.PatchedHTTPClientBuilder;
import ai.core.llm.ContextWindowErrors;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.Usage;
import ai.core.media.MediaHydrator;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.io.JsonEOFException;
import core.framework.http.ContentType;
import core.framework.http.HTTPClient;
import core.framework.http.HTTPClientException;
import core.framework.http.HTTPMethod;
import core.framework.http.HTTPRequest;
import core.framework.util.Strings;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

/**
 * @author stephen
 */
public class LiteLLMProvider extends LLMProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(LiteLLMProvider.class);
    private static final int GZIP_MIN_BYTES = 4096;

    static byte[] gzip(byte[] raw) {
        var out = new ByteArrayOutputStream(raw.length / 4);
        try (var gz = new GZIPOutputStream(out)) {
            gz.write(raw);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** Whether this model name selects the /responses transport instead of /chat/completions. */
    public static boolean isResponsesModel(String model) {
        return LiteLLMResponsesBridge.isResponsesModel(model);
    }

    private volatile String url;
    private volatile String token;
    private volatile String authHeaderName = "Authorization";
    private volatile String authHeaderValuePrefix = "Bearer ";
    // a core-ai-server older than 2.0.398 parses the gzipped request body as JSON and echoes the
    // Jackson error back as an SSE error event; the first rejection turns compression off for this
    // provider, so only one turn pays for the fallback
    private volatile boolean requestCompressionSupported = true;
    private final HTTPClient client;

    public LiteLLMProvider(LLMProviderConfig config, String url, String token) {
        super(config);
        this.url = stripTrailingSlashes(url);
        this.token = token;
        this.client = new PatchedHTTPClientBuilder()
                .connectTimeout(config.getConnectTimeout())
                .timeout(config.getTimeout())
                .http1Only(config.isHttp1Only())
                .trustAll()
                .build();
    }

    public LiteLLMProvider(LLMProviderConfig config, String url, String token, String authHeaderName, String authHeaderValuePrefix) {
        this(config, url, token);
        this.authHeaderName = authHeaderName;
        this.authHeaderValuePrefix = authHeaderValuePrefix;
    }

    /** Update the provider's endpoint and auth token at runtime, e.g. when the active login session changes. */
    public void updateCredentials(String url, String token) {
        this.url = stripTrailingSlashes(url);
        this.token = token;
    }

    /** Read-only endpoint view: lets a caller tell platform-mediated traffic from a direct provider. */
    public String endpoint() {
        return url;
    }

    @Override
    protected CompletionResponse doCompletion(CompletionRequest dto) {
        return doCompletionStream(dto, new DefaultStreamingCallback());
    }

    @Override
    protected CompletionResponse doCompletionStream(CompletionRequest dto, StreamingCallback callback) {
        if (LiteLLMResponsesBridge.isResponsesRequest(dto)) {
            return new LiteLLMResponsesBridge(client, url, token, config).completionStream(dto, callback);
        }
        return chatCompletionStream(dto, callback);
    }

    /**
     * Executes the completion transport directly, skipping the {@link LLMProvider} template
     * (preprocess/tracing/postprocess). For delegating providers that already ran the template,
     * e.g. the server gateway bridge; regular callers should use completionStream instead.
     */
    public CompletionResponse delegateCompletionStream(CompletionRequest dto, StreamingCallback callback) {
        return doCompletionStream(dto, callback);
    }

    @Override
    public EmbeddingResponse embeddings(EmbeddingRequest dto) {
        var req = new HTTPRequest(HTTPMethod.POST, url + "/embeddings");
        req.headers.put("Content-Type", ContentType.APPLICATION_JSON.toString());
        if (!Strings.isBlank(token)) {
            req.headers.put("Authorization", "Bearer " + token);
        }

        var bodyMap = Map.of(
                "model", config.getEmbeddingModel(),
                "input", dto.query()
        );
        req.body(JsonUtil.toJson(bodyMap).getBytes(StandardCharsets.UTF_8), ContentType.APPLICATION_JSON);

        var rsp = client.execute(req);
        if (rsp.statusCode != 200) {
            throw new RuntimeException("Embedding request failed: " + rsp.text());
        }

        return parseEmbeddingResponse(dto.query(), rsp.text());
    }

    @SuppressWarnings("unchecked")
    private EmbeddingResponse parseEmbeddingResponse(List<String> queries, String responseText) {
        var responseMap = (Map<String, Object>) JsonUtil.fromJson(Map.class, responseText);
        var dataList = (List<Map<String, Object>>) responseMap.get("data");
        var usageMap = (Map<String, Object>) responseMap.get("usage");

        var embeddings = new ArrayList<EmbeddingResponse.EmbeddingData>();
        for (var data : dataList) {
            int index = ((Number) data.get("index")).intValue();
            var embeddingList = (List<Number>) data.get("embedding");
            var vectors = embeddingList.stream()
                    .map(Number::doubleValue)
                    .toList();
            var embedding = new Embedding(vectors);
            embeddings.add(EmbeddingResponse.EmbeddingData.of(queries.get(index), embedding));
        }

        var usage = new Usage(
                ((Number) usageMap.get("prompt_tokens")).intValue(),
                0,
                ((Number) usageMap.get("total_tokens")).intValue()
        );

        return EmbeddingResponse.of(embeddings, usage);
    }

    @Override
    public RerankingResponse rerankings(RerankingRequest request) {
        return null;
    }

    @Override
    public CaptionImageResponse captionImage(CaptionImageRequest dto) {
        return null;
    }

    @Override
    public String name() {
        return "litellm";
    }

    @SuppressWarnings("unchecked")
    public CompletionResponse chatCompletionStream(CompletionRequest request, StreamingCallback callback) {
        MediaHydrator.assertNoUnhydratedRefs(request.messages);
        var extraBody = request.getExtraBody() != null ? request.getExtraBody() : config.resolveExtraBody(request.model);
        var reqUrl = url.contains("/chat/completions") ? url : url + "/chat/completions";
        var req = new HTTPRequest(HTTPMethod.POST, reqUrl);
        if (request.getTimeoutSeconds() != null) {
            req.timeout = Duration.ofSeconds(request.getTimeoutSeconds());
        }
        req.headers.put("Content-Type", ContentType.APPLICATION_JSON.toString());
        if (!Strings.isBlank(token)) {
            req.headers.put(authHeaderName, authHeaderValuePrefix + token);
        }
        LiteLLMResponsesBridge.applyGatewayHeaders(req, request);

        var bodyMap = (Map<String, Object>) JsonUtil.toMap(request);
        if (request.getReasoningEffortValue() != null) {
            bodyMap.put("reasoning_effort", request.getReasoningEffortValue());
        }
        if (extraBody instanceof Map<?, ?> extraMap) {
            bodyMap.putAll((Map<String, Object>) extraMap);
        }
        var rawBody = JsonUtil.toJson(bodyMap).getBytes(StandardCharsets.UTF_8);
        if (!requestCompressionSupported || rawBody.length < GZIP_MIN_BYTES || !LLMRetrySupport.isServerProxyEndpoint(reqUrl)) {
            req.body(rawBody, ContentType.APPLICATION_JSON);
            return executeSSERequest(req, callback, request.isPassthrough());
        }
        var compressed = gzip(rawBody);
        if (compressed.length >= rawBody.length) {
            req.body(rawBody, ContentType.APPLICATION_JSON);
            return executeSSERequest(req, callback, request.isPassthrough());
        }

        req.headers.put("Content-Encoding", "gzip");
        req.body(compressed, ContentType.APPLICATION_JSON);
        var probe = new LLMRetrySupport.OutputTrackingCallback(callback, request.isPassthrough());
        try {
            return executeSSERequest(req, probe, request.isPassthrough());
        } catch (LLMStreamException e) {
            // only a rejection the server sent before running the model can be resent; once anything
            // was delivered, a retry would duplicate output
            if (probe.outputEmitted() || !LLMRetrySupport.requestEncodingRejected(e)) throw e;
            requestCompressionSupported = false;
            LOGGER.warn("core-ai-server rejected the gzipped request body (server older than 2.0.398), "
                    + "retrying uncompressed and disabling request compression, endpoint={}", reqUrl);
            req.headers.remove("Content-Encoding");
            req.body(rawBody, ContentType.APPLICATION_JSON);
            return executeSSERequest(req, callback, request.isPassthrough());
        }
    }

    private CompletionResponse executeSSERequest(HTTPRequest req, StreamingCallback callback, boolean rawDataVisible) {
        var tracker = new LLMRetrySupport.OutputTrackingCallback(callback, rawDataVisible);
        boolean serverProxy = LLMRetrySupport.isServerProxyEndpoint(req.uri);
        CompletionResponse response = null;
        RuntimeException lastError = null;
        long firstFailureNanos = 0;
        int failures = 0;
        while (true) {
            if (callback.isCancelled()) break;
            try {
                response = consumeSSEStream(req, tracker);
                break;
            } catch (LLMStreamException e) {
                // an in-stream error event is a definitive upstream rejection; retrying cannot help
                throw e;
            } catch (RuntimeException e) {
                if (callback.isCancelled()) break;
                if (e instanceof HTTPClientException httpError) {
                    enrichAndThrow(req, httpError);
                }
                lastError = e;
                if (tracker.outputEmitted()) throw LLMRetrySupport.interruptedStream(req.uri, serverProxy, e);
                if (!LLMRetrySupport.retryable(e)) throw e;
                failures++;
                if (firstFailureNanos == 0) firstFailureNanos = System.nanoTime();
                if (!waitBeforeRetry(req.uri, serverProxy, failures, firstFailureNanos, tracker, e)) break;
            }
        }
        if (callback.isCancelled()) return cancelled(response, callback);
        if (response == null) {
            throw LLMRetrySupport.unavailable(req.uri, serverProxy, failures, firstFailureNanos, lastError);
        }
        completeCallbacks(response, callback);
        return response;
    }

    /**
     * core-ng's SSE transport reports only the status code, so a 400 context-length rejection would reach
     * the agent without the provider's message. Re-read the rejected request once to keep the body: the
     * upstream already refused it before running inference, so this costs no model tokens.
     */
    private void enrichAndThrow(HTTPRequest req, HTTPClientException error) {
        var statusCode = LLMRetrySupport.statusCode(error.getMessage());
        if (statusCode == null || statusCode != 400 && statusCode != 413 && statusCode != 422) {
            return;
        }
        try {
            var response = client.execute(req);
            if (response.statusCode >= 200 && response.statusCode < 300) {
                return;
            }
            var body = LLMRetrySupport.bodyText(response.text());
            // the request id is the only handle the provider's support team can look the call up by,
            // so it must survive into the error message that reaches the trace
            var requestId = LLMRetrySupport.isServerProxyEndpoint(req.uri)
                    ? null : ProviderRequestIds.fromHeaders(response.headers);
            var message = "LLM request rejected, statusCode=" + response.statusCode
                    + (requestId != null ? ", request_id=" + requestId : "")
                    + ", body=" + body;
            if (ContextWindowErrors.matches(body)) {
                throw new LLMContextWindowExceededException(message, error);
            }
            var rejected = new LLMStreamException(message);
            rejected.addSuppressed(error);
            throw rejected;
        } catch (LLMContextWindowExceededException | LLMStreamException e) {
            throw e;
        } catch (RuntimeException e) {
            error.addSuppressed(e);
        }
    }

    private boolean waitBeforeRetry(String uri, boolean serverProxy, int failures, long firstFailureNanos,
                                    StreamingCallback callback, RuntimeException error) {
        long delayMillis;
        if (serverProxy) {
            double jitter = ThreadLocalRandom.current().nextDouble(-LLMRetrySupport.SERVER_RETRY_JITTER, LLMRetrySupport.SERVER_RETRY_JITTER);
            delayMillis = LLMRetrySupport.retryDelayMillis(failures, jitter);
            long elapsedNanos = System.nanoTime() - firstFailureNanos;
            if (elapsedNanos + TimeUnit.MILLISECONDS.toNanos(delayMillis) > config.getServerRetryDuration().toNanos()) {
                LOGGER.warn("core-ai-server still unavailable after retries, endpoint={}, failures={}, elapsed={}ms, error={}",
                        uri, failures, elapsedNanos / 1_000_000L, LLMRetrySupport.errorMessage(error));
                return false;
            }
        } else {
            if (failures > LLMRetrySupport.MAX_RETRIES) return false;
            delayMillis = LLMRetrySupport.RETRY_WAIT_MILLIS;
        }
        LOGGER.warn("llm request failed, retrying, endpoint={}, failures={}, delay={}ms, error={}",
                uri, failures, delayMillis, LLMRetrySupport.errorMessage(error));
        return LLMRetrySupport.sleep(delayMillis, callback);
    }

    private CompletionResponse cancelled(CompletionResponse response, StreamingCallback callback) {
        if (!hasPartialContent(response)) {
            // cancelled before any content arrived — signal cancellation instead of a null response
            throw new CancellationException(CancelReason.USER_CANCELLED);
        }
        var choice = response.choices.getFirst();
        choice.message.content = (choice.message.content == null ? "" : choice.message.content) + "\n\n[interrupted]";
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

    private void completeCallbacks(CompletionResponse response, StreamingCallback callback) {
        var message = response.choices.getFirst().message;
        if (message != null) {
            if (!Strings.isBlank(message.reasoningContent)) {
                callback.onReasoningComplete(message.reasoningContent);
            }
            if (message.toolCalls != null && !message.toolCalls.isEmpty()) {
                message.toolCalls.removeIf(Objects::isNull);
                callback.onToolComplete(message.toolCalls);
            }
        }
        callback.onComplete();
    }

    private CompletionResponse consumeSSEStream(HTTPRequest req, StreamingCallback callback) {
        CompletionResponse response = null;
        boolean done = false;
        try (var eventSource = client.sse(req)) {
            callback.setActiveConnection(eventSource);
            // on the server-proxy endpoint the headers belong to our own server (and any ingress in
            // front of it), not to the upstream provider, so they must not be recorded as provider ids
            var providerRequestId = LLMRetrySupport.isServerProxyEndpoint(req.uri)
                    ? null : ProviderRequestIds.fromHeaders(eventSource.headers);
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
                if (responseId == null && chunk.responseId != null) responseId = chunk.responseId;
                if (chunk.usage != null && response != null) {
                    response.usage = chunk.usage;
                }
                if (chunk.choices == null || chunk.choices.isEmpty()) {
                    continue;
                }

                var choice = chunk.choices.getFirst();
                if (Objects.nonNull(choice.delta) && StringUtils.isNotEmpty(choice.delta.reasoningContent)) {
                    callback.onReasoningChunk(choice.delta.reasoningContent);
                }
                if (Objects.nonNull(choice.delta) && StringUtils.isNotEmpty(choice.delta.content)) {
                    callback.onChunk(choice.delta.content);
                }
                if (response == null) {
                    response = chunk;
                    LiteLLMChunkMerger.initializeFinalChoiceMessage(response);
                }
                LiteLLMChunkMerger.mergeChunkIntoFinalResponse(response, chunk, callback);
            }
            if (response != null) {
                response.responseId = responseId;
                response.providerRequestId = providerRequestId;
            }
            if (callback.isCancelled()) return response;
            LiteLLMResponsesBridge.normalizeFinishReason(response);
            requireCompleteStream(req.uri, response, done);
            return response;
        } finally {
            // Sync builders to String fields so partial response is usable on error/cancel
            if (response != null && response.choices != null && !response.choices.isEmpty()) {
                var finalChoice = response.choices.getFirst();
                if (finalChoice.message != null) {
                    finalChoice.message.finalizeStreamingFields();
                }
            }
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

    private boolean hasPartialContent(CompletionResponse response) {
        return response != null && response.choices != null && !response.choices.isEmpty()
                && response.choices.getFirst().message != null;
    }

    private String stripTrailingSlashes(String url) {
        if (url == null) return url;
        return url.replaceAll("/+$", "");
    }
}
