package ai.core.server.gateway;

import ai.core.server.domain.GatewayModelConfig;
import ai.core.sse.RawSseChannel;
import core.framework.api.http.HTTPStatus;
import core.framework.http.ContentType;
import core.framework.http.HTTPResponse;
import core.framework.web.Response;
import io.opentelemetry.api.trace.Span;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static ai.core.server.gateway.GatewaySupport.hasText;

/**
 * Shared proxy-path helpers for candidate capability filtering, rate-limit header passthrough,
 * terminal quota exhaustion responses, and SSE streaming with an optional first-event guard.
 *
 * @author stephen
 */
final class GatewayProxyAttemptSupport {
    static final String QUOTA_EXHAUSTED_CODE = "quota_exhausted";
    static final String QUOTA_EXHAUSTED_MESSAGE = "gateway quota exhausted and no overflow pool is available";
    private static final ContentType EVENT_STREAM = ContentType.create("text/event-stream", StandardCharsets.UTF_8);
    private static final List<String> FORWARDED_RATE_LIMIT_HEADERS = List.of(
            "Retry-After",
            "x-ratelimit-reset-requests",
            "x-ratelimit-reset-tokens");

    static List<PlannedAttempt> filterSupportedCandidates(List<PlannedAttempt> ordered, Map<String, Object> requestBody) {
        var filtered = new ArrayList<PlannedAttempt>(ordered.size());
        for (var candidate : ordered) {
            if (candidate.stage() == AttemptStage.PRIMARY_POOL || candidate.stage() == AttemptStage.MISSING_MODEL_DIRECT
                    || candidate.stage() == AttemptStage.LEGACY
                    || supportsRequest(candidate.modelConfig(), requestBody)) {
                filtered.add(candidate);
            }
        }
        return filtered.isEmpty() ? ordered : filtered;
    }

    static boolean supportsRequest(GatewayModelConfig model, Map<String, Object> requestBody) {
        if (model == null || requestBody == null) return true;
        if (Boolean.FALSE.equals(model.supportsVision) && hasVisualContent(requestBody)) return false;
        if (!hasTools(requestBody)) return true;
        return !Boolean.FALSE.equals(model.supportsTools);
    }

    static void forwardRateLimitHeaders(Response response, HTTPResponse upstream) {
        if (response == null || upstream == null || upstream.headers == null || upstream.headers.isEmpty()) return;
        for (var headerName : FORWARDED_RATE_LIMIT_HEADERS) {
            var value = GatewayUpstreamErrorClassifier.headerIgnoreCase(upstream.headers, headerName);
            if (hasText(value)) response.header(headerName, value);
        }
    }

    /**
     * Builds a terminal non-retryable quota exhaustion response when no overflow pool is available.
     * Uses HTTP 403 (FORBIDDEN) because core-ng 9.4.2's closed {@link HTTPStatus} enum does not define
     * HTTP 402; both LLMRetrySupport and OpenAI/Anthropic SDKs treat 403 as non-retryable.
     */
    static Response terminalQuotaExhaustedResponse(HTTPResponse upstream, byte[] serializedBody) {
        var response = Response.bytes(serializedBody);
        response.status(HTTPStatus.FORBIDDEN);
        response.contentType(ContentType.APPLICATION_JSON);
        forwardRateLimitHeaders(response, upstream);
        return response;
    }

    static Map<String, Object> terminalQuotaExhaustedBody(GatewayEndpointType endpoint) {
        var error = new LinkedHashMap<String, Object>();
        if (endpoint == GatewayEndpointType.MESSAGES) {
            error.put("type", "permission_error");
            error.put("code", QUOTA_EXHAUSTED_CODE);
            error.put("message", QUOTA_EXHAUSTED_MESSAGE);
            var body = new LinkedHashMap<String, Object>();
            body.put("type", "error");
            body.put("error", error);
            return body;
        }
        error.put("type", QUOTA_EXHAUSTED_CODE);
        error.put("code", QUOTA_EXHAUSTED_CODE);
        error.put("message", QUOTA_EXHAUSTED_MESSAGE);
        return Map.of("error", error);
    }

    static void streamAnthropicEvents(GatewayProxyService service, GatewayUpstreamCall call,
                                      RawSseChannel<?> channel, Span span, FirstEventGuard emitted) {
        var translator = new AnthropicMessagesStream(call.requestedModel());
        var output = new StringBuilder();
        var ttft = new GatewayProxyTrace.TimeToFirstToken();
        try (var source = service.sse(call.request(), call.provider())) {
            GatewayProxyTrace.recordRequestId(span, source.headers);
            for (var event : source) {
                GatewayProxyTrace.recordStreamUsage(span, event.data());
                GatewayProxyTrace.recordStreamText(ttft, span, output, event.data());
                for (var translated : translator.onEvent(event.type(), event.data())) {
                    if (emitted != null) emitted.markEmitted();
                    channel.sendRawEvent(translated.event(), translated.data());
                }
                if ("[DONE]".equals(event.data())) break;
            }
        }
        for (var translated : translator.finish()) {
            if (emitted != null) emitted.markEmitted();
            channel.sendRawEvent(translated.event(), translated.data());
        }
        GatewayProxyTrace.output(span, output.toString());
    }

    static void streamEvents(GatewayProxyService service, GatewayUpstreamCall call,
                             RawSseChannel<?> channel, Span span, FirstEventGuard emitted) {
        var output = new StringBuilder();
        var ttft = new GatewayProxyTrace.TimeToFirstToken();
        try (var source = service.sse(call.request(), call.provider())) {
            GatewayProxyTrace.recordRequestId(span, source.headers);
            for (var event : source) {
                if (emitted != null) emitted.markEmitted();
                channel.sendRawEvent(event.type(), event.data());
                GatewayProxyTrace.recordStreamUsage(span, event.data());
                GatewayProxyTrace.recordStreamText(ttft, span, output, event.data());
                if ("[DONE]".equals(event.data())) break;
            }
        }
        GatewayProxyTrace.output(span, output.toString());
    }

    static Response bufferedStream(GatewayProxyService service, GatewayUpstreamCall call,
                                   Span span, GatewayEndpointType endpoint, FirstEventGuard emitted) {
        var builder = new StringBuilder();
        var output = new StringBuilder();
        var ttft = new GatewayProxyTrace.TimeToFirstToken();
        var translator = AnthropicMessagesBridge.active(endpoint, call.provider())
                ? new AnthropicMessagesStream(call.requestedModel()) : null;
        try (var source = service.sse(call.request(), call.provider())) {
            GatewayProxyTrace.recordRequestId(span, source.headers);
            for (var event : source) {
                GatewayProxyTrace.recordStreamUsage(span, event.data());
                GatewayProxyTrace.recordStreamText(ttft, span, output, event.data());
                if (translator == null) {
                    if (emitted != null) emitted.markEmitted();
                    appendEvent(builder, event.id(), event.type(), event.data());
                } else {
                    for (var translated : translator.onEvent(event.type(), event.data())) {
                        if (emitted != null) emitted.markEmitted();
                        appendEvent(builder, null, translated.event(), translated.data());
                    }
                }
                if ("[DONE]".equals(event.data())) break;
            }
        }
        if (translator != null) {
            for (var translated : translator.finish()) {
                if (emitted != null) emitted.markEmitted();
                appendEvent(builder, null, translated.event(), translated.data());
            }
        }
        GatewayProxyTrace.output(span, output.toString());
        return Response.bytes(builder.toString().getBytes(StandardCharsets.UTF_8)).contentType(EVENT_STREAM);
    }

    private static void appendEvent(StringBuilder builder, String id, String type, String data) {
        if (hasText(id)) builder.append("id: ").append(id).append('\n');
        if (hasText(type)) builder.append("event: ").append(type).append('\n');
        if (data != null) {
            for (var line : data.split("\\R", -1)) {
                builder.append("data: ").append(line).append('\n');
            }
        }
        builder.append('\n');
    }

    private static boolean hasTools(Map<String, Object> requestBody) {
        if (requestBody.get("tools") instanceof List<?> tools && !tools.isEmpty()) return true;
        return requestBody.get("functions") instanceof List<?> functions && !functions.isEmpty();
    }

    private static boolean hasVisualContent(Map<String, Object> requestBody) {
        if (containsVisualItem(requestBody.get("messages"))) return true;
        return containsVisualItem(requestBody.get("input"));
    }

    private static boolean containsVisualItem(Object value) {
        if (!(value instanceof List<?> items)) return false;
        for (var item : items) {
            if (!(item instanceof Map<?, ?> map)) continue;
            if (isVisualType(map.get("type"))) return true;
            if (containsVisualContentBlocks(map.get("content"))) return true;
        }
        return false;
    }

    private static boolean containsVisualContentBlocks(Object content) {
        if (!(content instanceof List<?> blocks)) return false;
        for (var block : blocks) {
            if (!(block instanceof Map<?, ?> map)) continue;
            if (isVisualType(map.get("type"))) return true;
            if ("tool_result".equals(map.get("type")) && containsVisualContentBlocks(map.get("content"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isVisualType(Object typeValue) {
        if (!(typeValue instanceof String type)) return false;
        return "image_url".equals(type) || "input_image".equals(type) || "image".equals(type)
                || "video".equals(type) || "video_url".equals(type);
    }

    private GatewayProxyAttemptSupport() {
    }

    static final class FirstEventGuard {
        private boolean emitted;

        void markEmitted() {
            emitted = true;
        }

        boolean isEmitted() {
            return emitted;
        }
    }
}
