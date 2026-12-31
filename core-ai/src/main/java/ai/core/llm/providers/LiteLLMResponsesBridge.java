package ai.core.llm.providers;

import ai.core.http.GatewayHeaderCodec;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.ResponseFormatRejection;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.media.MediaHydrator;
import ai.core.utils.JsonUtil;
import core.framework.http.ContentType;
import core.framework.http.HTTPClient;
import core.framework.http.HTTPClientException;
import core.framework.http.HTTPMethod;
import core.framework.http.HTTPRequest;
import core.framework.util.Strings;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

final class LiteLLMResponsesBridge {
    private static final String SESSION_ID_HEADER = "x-session-id";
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
        MediaHydrator.assertNoUnhydratedRefs(request.messages);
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

        return executeSSERequest(req, callback, request);
    }

    private CompletionResponse executeSSERequest(HTTPRequest req, StreamingCallback callback, CompletionRequest request) {
        var tracker = new LLMRetrySupport.OutputTrackingCallback(callback, request.isPassthrough());
        boolean serverEndpoint = LLMRetrySupport.isServerEndpoint(req.uri);
        CompletionResponse response = null;
        RuntimeException lastError = null;
        long firstFailureNanos = 0;
        int failures = 0;
        while (true) {
            if (callback.isCancelled()) break;
            try {
                response = readCompleteResponse(req, tracker, serverEndpoint);
                break;
            } catch (LLMStreamException e) {
                throw e;
            } catch (RuntimeException e) {
                if (callback.isCancelled()) break;
                if (e instanceof HTTPClientException httpError && (request.responseFormat == null || !ResponseFormatRejection.matches(httpError))) {
                    LLMRetrySupport.enrichAndThrow(client, req, httpError);
                }
                lastError = e;
                if (tracker.outputEmitted()) throw LLMRetrySupport.interruptedStream(req.uri, serverEndpoint, e);
                if (!LLMRetrySupport.retryable(e)) throw e;
                failures++;
                if (firstFailureNanos == 0) firstFailureNanos = System.nanoTime();
                if (!LLMRetrySupport.waitBeforeRetry(req.uri, config.getServerRetryDuration(), failures, firstFailureNanos, tracker, e)) break;
            }
        }
        if (callback.isCancelled()) return ResponsesStream.cancelled(response, callback);
        if (response == null) {
            throw LLMRetrySupport.unavailable(req.uri, serverEndpoint, failures, firstFailureNanos, lastError);
        }
        return ResponsesStream.completed(response, callback);
    }

    private CompletionResponse readCompleteResponse(HTTPRequest req, StreamingCallback tracker, boolean serverEndpoint) {
        var result = ResponsesStream.read(client, req, tracker);
        if (!tracker.isCancelled() && !result.terminated()) {
            throw LLMRetrySupport.incompleteStream(req.uri, serverEndpoint, "before the response was complete");
        }
        return result.response();
    }
}
