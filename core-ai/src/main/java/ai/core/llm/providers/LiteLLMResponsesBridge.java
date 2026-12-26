package ai.core.llm.providers;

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
                response = ResponsesStream.read(client, req, callback).response();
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
        if (callback.isCancelled()) return ResponsesStream.cancelled(response, callback);
        if (response == null) {
            if (lastError != null) {
                throw lastError;
            }
            throw new RuntimeException("LLM responses stream returned no data, uri=" + req.uri);
        }
        return ResponsesStream.completed(response, callback);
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
}
