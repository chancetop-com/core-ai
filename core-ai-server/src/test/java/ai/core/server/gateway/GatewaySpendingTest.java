package ai.core.server.gateway;

import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.QuotaExceededException;
import ai.core.server.web.auth.AuthContext;
import ai.core.sse.RawSseChannel;
import ai.core.utils.JsonUtil;
import core.framework.http.HTTPMethod;
import core.framework.web.Invocation;
import core.framework.web.Request;
import core.framework.web.WebContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author Xander
 */
class GatewaySpendingTest {
    private static final String MESSAGE = "daily spending limit of $5.00 reached";
    private ApiUserQuotaService quotaService;
    private GatewaySpendingGuard guard;
    private RawSseChannel<?> channel;

    @BeforeEach
    void setUp() {
        quotaService = mock(ApiUserQuotaService.class);
        guard = new GatewaySpendingGuard();
        guard.apiUserQuotaService = quotaService;
        channel = mock(RawSseChannel.class);
    }

    @Test
    void coversEveryGatewayCallThatCostsMoney() {
        for (var path : List.of("chat/completions", "responses", "messages", "images/generations", "images/edits",
            "videos", "decisions", "audio/transcriptions", "audio/speech")) {
            assertTrue(GatewaySpendingInterceptor.costsMoney(HTTPMethod.POST, "/api/gateway/v1/" + path), path);
        }
        assertFalse(GatewaySpendingInterceptor.costsMoney(HTTPMethod.POST, "/api/gateway/v1/messages/count_tokens"));
        assertFalse(GatewaySpendingInterceptor.costsMoney(HTTPMethod.GET, "/api/gateway/v1/models"));
        assertFalse(GatewaySpendingInterceptor.costsMoney(HTTPMethod.GET, "/api/gateway/v1/videos/video-1"));
        assertFalse(GatewaySpendingInterceptor.costsMoney(HTTPMethod.POST, "/api/sessions"));
    }

    @Test
    void refusesACallBeforeItReachesTheGateway() throws Exception {
        limitReached();
        var invocation = invocation("/api/gateway/v1/images/generations");

        assertThrows(QuotaExceededException.class, () -> new GatewaySpendingInterceptor(quotaService).intercept(invocation));
        verify(invocation, never()).proceed();
    }

    @Test
    void leavesOtherPathsAlone() throws Exception {
        limitReached();
        var invocation = invocation("/api/auth/me");

        new GatewaySpendingInterceptor(quotaService).intercept(invocation);

        verify(invocation).proceed();
        verifyNoInteractions(quotaService);
    }

    @Test
    void staysSilentBelowTheLimit() {
        assertFalse(guard.refuse("user-1", GatewayEndpointType.MESSAGES, channel));

        verify(quotaService).checkCostQuota("user-1");
        verifyNoInteractions(channel);
    }

    @Test
    void reportsTheLimitInTheFormatOfChatCompletions() {
        limitReached();

        assertTrue(guard.refuse("user-1", GatewayEndpointType.CHAT_COMPLETIONS, channel));

        verify(channel).close();
        var event = ArgumentCaptor.forClass(String.class);
        verify(channel).sendRawData(event.capture());
        verify(channel, never()).sendRawEvent(any(), any());
        assertEquals(Map.of("error", Map.of("type", "insufficient_quota", "code", "insufficient_quota", "message", MESSAGE)),
            JsonUtil.toMap(event.getValue()));
    }

    @Test
    void reportsTheLimitInTheFormatOfAnthropicMessages() {
        assertEquals(Map.of("type", "error", "error", Map.of("type", "rate_limit_error", "message", MESSAGE)),
            errorEvent(GatewayEndpointType.MESSAGES));
    }

    @Test
    void reportsTheLimitInTheFormatOfResponses() {
        assertEquals(Map.of("type", "error", "code", "insufficient_quota", "message", MESSAGE),
            errorEvent(GatewayEndpointType.RESPONSES));
    }

    private Map<String, Object> errorEvent(GatewayEndpointType endpoint) {
        limitReached();
        assertTrue(guard.refuse("user-1", endpoint, channel));
        verify(channel).close();
        var event = ArgumentCaptor.forClass(String.class);
        verify(channel).sendRawEvent(eq("error"), event.capture());
        return JsonUtil.toMap(event.getValue());
    }

    private void limitReached() {
        doThrow(new QuotaExceededException(MESSAGE)).when(quotaService).checkCostQuota("user-1");
    }

    private Invocation invocation(String path) {
        var request = mock(Request.class);
        when(request.method()).thenReturn(HTTPMethod.POST);
        when(request.path()).thenReturn(path);
        var context = mock(WebContext.class);
        when(context.request()).thenReturn(request);
        when(context.get(AuthContext.USER_ID_KEY)).thenReturn("user-1");
        var invocation = mock(Invocation.class);
        when(invocation.context()).thenReturn(context);
        return invocation;
    }
}
