package ai.core.llm.providers;

import ai.core.agent.CancelReason;
import ai.core.agent.CancellationException;
import ai.core.http.GatewayHeaderCodec;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.utils.JsonUtil;
import core.framework.http.ContentType;
import core.framework.http.HTTPClient;
import core.framework.http.HTTPMethod;
import core.framework.http.HTTPRequest;
import core.framework.util.Strings;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

final class LiteLLMResponsesBridge {
    private static final int MAX_RETRIES = 3;
    private static final Duration RETRY_WAIT_TIME = Duration.ofSeconds(3);

    // session id header consumed by the core-ai gateway to merge one conversation into a single trace
    private static final String SESSION_ID_HEADER = "x-session-id";
    // agent name header consumed by the core-ai gateway to synthesize an agent layer above the LLM span
    private static final String AGENT_NAME_HEADER = "x-agent-name";

    static void applyGatewayHeaders(HTTPRequest req, CompletionRequest request) {
        if (!Strings.isBlank(request.getSessionId())) {
            req.headers.put(SESSION_ID_HEADER, GatewayHeaderCodec.encode(request.getSessionId()));
        }
        if (!Strings.isBlank(request.getName())) {
            req.headers.put(AGENT_NAME_HEADER, GatewayHeaderCodec.encode(request.getName()));
        }
    }

    // The Gemini OpenAI-compatible layer ends tool-call streams with finish_reason "stop"
    // instead of "tool_calls", which would silently drop the tool execution in agent loops
    // that branch on the finish reason; a "stop" with collected tool calls is contradictory
    // in OpenAI semantics, so normalize it to TOOL_CALLS.
    static void normalizeFinishReason(CompletionResponse response) {
        if (response == null || response.choices == null || response.choices.isEmpty()) return;
        var choice = response.choices.getFirst();
        if (choice.finishReason == FinishReason.STOP && choice.message != null
                && choice.message.toolCalls != null && !choice.message.toolCalls.isEmpty()) {
            choice.finishReason = FinishReason.TOOL_CALLS;
        }
    }

    static boolean isResponsesModel(String model) {
        return LiteLLMResponsesRequestMapper.isResponsesModel(model);
    }

    /**
     * Selects the /responses transport when the request asks for it explicitly, the model name
     * carries the routing-convention responses/ marker, or any message contains FILE content
     * (PDF attachments are only expressible through the responses transport).
     */
    static boolean isResponsesRequest(CompletionRequest request) {
        if ("responses".equals(request.getEndpoint())) return true;
        if (isResponsesModel(request.model)) return true;
        return CompletionRequest.containsFileContent(request.messages);
    }

    static Map<String, Object> toResponsesBody(CompletionRequest request) {
        return LiteLLMResponsesRequestMapper.toResponsesBody(request);
    }

    private final HTTPClient client;
    private final String url;
    private final String token;
    private final LLMProviderConfig config;

    LiteLLMResponsesBridge(HTTPClient client, String url, String token, LLMProviderConfig config) {
        this.client = client;
        this.url = url;
        this.token = token;
        this.config = config;
    }

    CompletionResponse completionStream(CompletionRequest request, StreamingCallback callback) {
        var extraBody = request.getExtraBody() != null ? request.getExtraBody() : config.resolveExtraBody(request.model);
        var reqUrl = url.contains("/responses") ? url : url + "/responses";
        var req = new HTTPRequest(HTTPMethod.POST, reqUrl);
        if (request.getTimeoutSeconds() != null) {
            req.timeout = Duration.ofSeconds(request.getTimeoutSeconds());
        }
        req.headers.put("Content-Type", ContentType.APPLICATION_JSON.toString());
        if (!Strings.isBlank(token)) {
            req.headers.put("Authorization", "Bearer " + token);
        }
        applyGatewayHeaders(req, request);

        var bodyMap = toResponsesBody(request);
        if (extraBody instanceof Map<?, ?> extraMap) {
            bodyMap.putAll(LiteLLMResponsesUtil.asStringObjectMap(extraMap));
        }
        req.body(JsonUtil.toJson(bodyMap).getBytes(StandardCharsets.UTF_8), ContentType.APPLICATION_JSON);

        return executeSSERequest(req, callback, request.responseFormat != null);
    }

    private CompletionResponse executeSSERequest(HTTPRequest req, StreamingCallback callback, boolean formatted) {
        CompletionResponse response = null;
        RuntimeException lastError = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            if (callback.isCancelled()) break;
            try {
                response = consumeSSEStream(req, callback);
                break;
            } catch (LLMStreamException e) {
                // an in-stream error event is a definitive upstream rejection; retrying cannot help
                throw e;
            } catch (RuntimeException e) {
                if (callback.isCancelled()) break;
                if (formatted && !LLMRetrySupport.retryable(e)) throw e;
                lastError = e;
                if (attempt < MAX_RETRIES && !retrySleep()) break;
            }
        }
        if (callback.isCancelled() && !hasPartialContent(response)) {
            // cancelled before any content arrived — signal cancellation instead of a null response
            throw new CancellationException(CancelReason.USER_CANCELLED);
        }
        if (callback.isCancelled()) {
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
        if (response == null) {
            if (lastError != null) {
                throw lastError;
            }
            throw new RuntimeException("LLM responses stream returned no data, uri=" + req.uri);
        }
        completeCallbacks(response, callback);
        return response;
    }

    private CompletionResponse consumeSSEStream(HTTPRequest req, StreamingCallback callback) {
        var state = new LiteLLMResponsesStreamState();
        String providerRequestId;
        try (var eventSource = client.sse(req)) {
            callback.setActiveConnection(eventSource);
            // on the server-proxy endpoint the headers belong to our own server, not to the upstream
            // provider, so they must not be recorded as provider ids
            providerRequestId = LLMRetrySupport.isServerProxyEndpoint(req.uri)
                    ? null : ProviderRequestIds.fromHeaders(eventSource.headers);
            for (var event : eventSource) {
                if (callback.isCancelled()) break;
                for (var payload : LiteLLMResponsesStreamState.responsePayloads(event.data())) {
                    state.accept(JsonUtil.fromJson(Map.class, payload), callback);
                }
            }
        } finally {
            state.finalizeResponse();
        }
        var response = state.response();
        response.providerRequestId = providerRequestId;
        return response;
    }

    private void completeCallbacks(CompletionResponse response, StreamingCallback callback) {
        var message = response.choices.getFirst().message;
        if (!Strings.isBlank(message.reasoningContent)) {
            callback.onReasoningComplete(message.reasoningContent);
        }
        if (message.toolCalls != null && !message.toolCalls.isEmpty()) {
            message.toolCalls.removeIf(Objects::isNull);
            callback.onToolComplete(message.toolCalls);
        }
        callback.onComplete();
    }

    private boolean retrySleep() {
        try {
            Thread.sleep(RETRY_WAIT_TIME.toMillis());
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private boolean hasPartialContent(CompletionResponse response) {
        if (response == null || response.choices == null || response.choices.isEmpty()) return false;
        var message = response.choices.getFirst().message;
        return message != null && (!Strings.isBlank(message.content) || !Strings.isBlank(message.reasoningContent));
    }
}
