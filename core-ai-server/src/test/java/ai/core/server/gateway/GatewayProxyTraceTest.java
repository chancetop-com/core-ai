package ai.core.server.gateway;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import java.util.Map;
import java.util.TreeMap;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class GatewayProxyTraceTest {
    private static final AttributeKey<String> PROVIDER_REQUEST_ID = AttributeKey.stringKey("provider.request_id");

    @Test
    void recordsProviderRequestIdFromUpstreamHeaders() {
        var span = validSpan();
        var headers = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        headers.put("X-Request-Id", "req-1");

        GatewayProxyTrace.recordRequestId(span, headers);

        verify(span).setAttribute(PROVIDER_REQUEST_ID, "req-1");
    }

    @Test
    void skipsTheAttributeWhenTheProviderSentNoRequestId() {
        var span = validSpan();

        GatewayProxyTrace.recordRequestId(span, Map.of());

        verify(span, never()).setAttribute(anyStringKey(), anyString());
    }

    @Test
    void skipsAnInvalidSpanWithoutTouchingIt() {
        var span = mock(Span.class);
        when(span.getSpanContext()).thenReturn(SpanContext.getInvalid());

        GatewayProxyTrace.recordRequestId(span, Map.of("x-request-id", "req-1"));

        verify(span, never()).setAttribute(anyStringKey(), anyString());
    }

    private static AttributeKey<String> anyStringKey() {
        return ArgumentMatchers.<AttributeKey<String>>any();
    }

    private static String anyString() {
        return ArgumentMatchers.<String>any();
    }

    private static Span validSpan() {
        var span = mock(Span.class);
        when(span.getSpanContext()).thenReturn(SpanContext.create(
                "0af7651916cd43dd8448eb211c80319c", "b7ad6b7169203331", TraceFlags.getSampled(), TraceState.getDefault()));
        return span;
    }
}
