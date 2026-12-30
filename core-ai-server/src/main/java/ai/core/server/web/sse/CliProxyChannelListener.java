package ai.core.server.web.sse;

import ai.core.llm.LLMProviders;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.QuotaExceededException;
import ai.core.server.gateway.GatewayLLMProvider;
import ai.core.server.gateway.GatewayTrafficPlane;
import ai.core.server.web.auth.AuthContext;
import ai.core.sse.RawSseChannel;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import core.framework.web.Request;
import core.framework.web.WebContext;
import core.framework.web.exception.BadRequestException;
import core.framework.web.sse.Channel;
import core.framework.web.sse.ChannelListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * OpenAI-compatible chat completions endpoint for the core-ai CLI (and ACP runner):
 * always streams over SSE and routes through the internal LLM provider stack, so
 * models can fall back to the static provider when the gateway has no route.
 * <p>
 * Legacy path {@value #LEGACY_PATH} is kept as a deprecated alias for older CLI
 * binaries and will be removed once the CLI fleet has migrated.
 * <p>
 * The daily spending limit is reported as an error event: the CLI shows it at once, while it would retry a 429.
 */
public class CliProxyChannelListener implements ChannelListener<Object> {
    private static final Logger LOGGER = LoggerFactory.getLogger(CliProxyChannelListener.class);

    public static final String PATH = "/api/cli/v1/chat/completions";
    public static final String LEGACY_PATH = "/api/litellm/v1/chat/completions";
    private static final int MAX_DECOMPRESSED_BYTES = 20 * 1024 * 1024;
    private static final String OVERFLOW_MESSAGE = "the reply was cut off because this client received it too slowly, "
            + "check the network connection and send the message again";

    static byte[] decodeBody(byte[] body, String contentEncoding) {
        if (contentEncoding == null || !"gzip".equalsIgnoreCase(contentEncoding.trim())) {
            return body;
        }
        try (var gz = new GZIPInputStream(new ByteArrayInputStream(body));
             var out = new ByteArrayOutputStream(Math.min(body.length * 4, MAX_DECOMPRESSED_BYTES))) {
            var buffer = new byte[8192];
            int total = 0;
            int read = gz.read(buffer);
            while (read != -1) {
                total += read;
                if (total > MAX_DECOMPRESSED_BYTES) {
                    throw new BadRequestException("decompressed request body exceeds limit");
                }
                out.write(buffer, 0, read);
                read = gz.read(buffer);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new BadRequestException("invalid gzip request body", "INVALID_REQUEST", e);
        }
    }

    @Inject
    LLMProviders llmProviders;

    @Inject
    WebContext webContext;

    @Inject
    ApiUserQuotaService apiUserQuotaService;

    @Override
    public void onConnect(Request request, Channel<Object> channel, String lastEventId) {
        if (request.requestURL().startsWith(LEGACY_PATH)) {
            LOGGER.warn("deprecated endpoint {} used, migrate to {}", LEGACY_PATH, PATH);
        }
        var body = request.body().orElseThrow(() -> new BadRequestException("body is required"));
        var contentEncoding = request.header("Content-Encoding").orElse(null);
        var completionRequest = parseRequest(decodeBody(body, contentEncoding));
        // OpenAI-compatible proxy surface: forward the client's payload verbatim, upstream errors included
        completionRequest.setPassthrough(true);
        var model = completionRequest.model;
        if (model == null || model.isBlank()) throw new BadRequestException("model is required");

        var rawChannel = (RawSseChannel<Object>) channel;
        rawChannel.setOverflowData(errorEvent(OVERFLOW_MESSAGE, "client_too_slow"));

        var userId = AuthContext.userId(webContext);
        if (spendingLimitReached(userId, rawChannel)) return;

        try {
            var callback = new StreamingCallback() {
                @Override
                public void onChunk(String chunk) {
                }

                @Override
                public void onRawData(String sseData) {
                    rawChannel.sendRawData(sseData);
                }
            };
            var provider = llmProviders.getProvider();
            CompletionResponse response;
            if (provider instanceof GatewayLLMProvider gatewayProvider) {
                response = gatewayProvider.completionStream(completionRequest, callback, GatewayTrafficPlane.EXTERNAL);
            } else {
                response = provider.completionStream(completionRequest, callback, null, false);
            }
            logUpstreamRequestId(model, completionRequest.getSessionId(), response);
        } catch (RuntimeException e) {
            // The upstream rejected the request (e.g. 400 context-length exceeded). The SSE response is
            // already committed as 200, so surface the real error to the client as an OpenAI-style error
            // event instead of closing the stream silently — the client otherwise reports a misleading
            // "LLM stream returned no data" and the actual failure never reaches its trace.
            rawChannel.sendRawData(errorEvent(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(),
                    "invalid_request_error"));
            throw e;
        }
        LOGGER.info(userId);
        rawChannel.sendRawData("[DONE]");
        channel.close();
    }

    private boolean spendingLimitReached(String userId, RawSseChannel<Object> channel) {
        try {
            apiUserQuotaService.checkCostQuota(userId);
            return false;
        } catch (QuotaExceededException e) {
            LOGGER.warn("cli proxy call refused, userId={}, reason={}", userId, e.getMessage());
            channel.sendRawData(errorEvent(e.getMessage(), "insufficient_quota"));
            channel.close();
            return true;
        }
    }

    private String errorEvent(String message, String type) {
        return JsonUtil.toJson(Map.of("error", Map.of("message", message, "type", type)));
    }

    private CompletionRequest parseRequest(byte[] body) {
        var bodyStr = new String(body, StandardCharsets.UTF_8);
        return JsonUtil.fromJson(CompletionRequest.class, bodyStr);
    }

    // This channel runs untraced (the CLI client owns the span of the call), so the upstream request
    // id is logged here: it is the only handle left when a provider is asked to investigate a call.
    private void logUpstreamRequestId(String model, String sessionId, CompletionResponse response) {
        if (response == null || response.responseId == null && response.providerRequestId == null) return;
        LOGGER.info("cli proxy completion, model={}, sessionId={}, responseId={}, providerRequestId={}",
                model, sessionId, response.responseId, response.providerRequestId);
    }
}
