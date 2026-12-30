package ai.core.server.web.sse;

import ai.core.llm.LLMProviders;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.QuotaExceededException;
import ai.core.server.gateway.GatewayLLMProvider;
import ai.core.server.gateway.GatewayTrafficPlane;
import ai.core.server.web.auth.AuthContext;
import ai.core.sse.RawSseChannel;
import ai.core.utils.JsonUtil;
import core.framework.web.Request;
import core.framework.web.WebContext;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class CliProxyChannelListenerTest {
    @Test
    void decodeBodyReturnsPlainPayloadUnchanged() {
        byte[] raw = "{\"model\":\"deepseek-flash\"}".getBytes(StandardCharsets.UTF_8);

        assertArrayEquals(raw, CliProxyChannelListener.decodeBody(raw, null));
        assertArrayEquals(raw, CliProxyChannelListener.decodeBody(raw, "identity"));
    }

    @Test
    void decodeBodyDecompressesGzipPayload() throws IOException {
        String payload = "{\"model\":\"deepseek-flash\",\"messages\":[\"" + "hello ".repeat(500) + "\"]}";
        byte[] raw = payload.getBytes(StandardCharsets.UTF_8);
        var out = new ByteArrayOutputStream();
        try (var gz = new GZIPOutputStream(out)) {
            gz.write(raw);
        }

        byte[] decoded = CliProxyChannelListener.decodeBody(out.toByteArray(), "gzip");

        assertEquals(payload, new String(decoded, StandardCharsets.UTF_8));
    }

    @Test
    void decodeBodyRejectsCorruptGzipPayload() {
        byte[] invalid = "not-gzip".getBytes(StandardCharsets.UTF_8);

        assertThrows(BadRequestException.class, () -> CliProxyChannelListener.decodeBody(invalid, "gzip"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void onConnectRoutesGatewayLLMProviderThroughExternalPlane() {
        var listener = new CliProxyChannelListener();
        var providers = mock(LLMProviders.class);
        var gatewayProvider = mock(GatewayLLMProvider.class);
        when(providers.getProvider()).thenReturn(gatewayProvider);
        listener.llmProviders = providers;
        listener.webContext = mock(WebContext.class);
        listener.apiUserQuotaService = mock(ApiUserQuotaService.class);

        var request = mock(Request.class);
        when(request.requestURL()).thenReturn(CliProxyChannelListener.PATH);
        when(request.body()).thenReturn(Optional.of("{\"model\":\"claude-sonnet\",\"messages\":[]}".getBytes(StandardCharsets.UTF_8)));
        when(request.header("Content-Encoding")).thenReturn(Optional.empty());

        var channel = (RawSseChannel<Object>) mock(RawSseChannel.class);

        listener.onConnect(request, channel, null);

        verify(gatewayProvider).completionStream(any(CompletionRequest.class), any(StreamingCallback.class), eq(GatewayTrafficPlane.EXTERNAL));
        verify(channel).setOverflowData(contains("received it too slowly"));
        verify(channel).sendRawData("[DONE]");
        verify(channel).close();
    }

    @SuppressWarnings("unchecked")
    @Test
    void onConnectTellsTheClientThatTheSpendingLimitIsReachedWithoutCallingAModel() {
        var listener = new CliProxyChannelListener();
        listener.llmProviders = mock(LLMProviders.class);
        listener.webContext = mock(WebContext.class);
        when(listener.webContext.get(AuthContext.USER_ID_KEY)).thenReturn("user-1");
        listener.apiUserQuotaService = mock(ApiUserQuotaService.class);
        doThrow(new QuotaExceededException("daily spending limit of $5.00 reached")).when(listener.apiUserQuotaService).checkCostQuota("user-1");
        var request = mock(Request.class);
        when(request.requestURL()).thenReturn(CliProxyChannelListener.PATH);
        when(request.body()).thenReturn(Optional.of("{\"model\":\"claude-sonnet\",\"messages\":[]}".getBytes(StandardCharsets.UTF_8)));
        when(request.header("Content-Encoding")).thenReturn(Optional.empty());
        var channel = (RawSseChannel<Object>) mock(RawSseChannel.class);

        listener.onConnect(request, channel, null);

        verify(channel).close();
        var event = ArgumentCaptor.forClass(String.class);
        verify(channel).sendRawData(event.capture());
        assertEquals(Map.of("error", Map.of("type", "insufficient_quota", "message", "daily spending limit of $5.00 reached")),
            JsonUtil.toMap(event.getValue()));
        verifyNoInteractions(listener.llmProviders);
    }
}
