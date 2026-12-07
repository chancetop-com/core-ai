package ai.core.server.trace.service;

import ai.core.server.trace.TraceAttribute;
import ai.core.server.trace.domain.Span;
import ai.core.server.trace.domain.Trace;

import java.util.Map;

/**
 * Gateway routing attributes projected onto the persisted trace/span columns: which traffic plane and pool
 * served the call, and whether it crossed pools. Shared by the CLI/desktop ingest path and the OTLP path so
 * both store the same values.
 *
 * @author stephen
 */
final class TraceRoutingFields {
    static void applyToSpan(Span span, Map<String, String> attributes) {
        if (attributes == null) return;
        span.trafficPlane = IngestTraceHelper.attr(attributes, TraceAttribute.GATEWAY_TRAFFIC_PLANE);
        span.routingPool = IngestTraceHelper.attr(attributes, TraceAttribute.GATEWAY_ROUTING_POOL);
        span.requestedPool = IngestTraceHelper.attr(attributes, TraceAttribute.GATEWAY_REQUESTED_POOL);
        span.crossPoolFallback = crossPoolFallback(attributes);
        span.fallbackReason = IngestTraceHelper.attr(attributes, TraceAttribute.GATEWAY_FALLBACK_REASON);
    }

    static void applyToTrace(Trace trace, Map<String, String> attributes) {
        if (attributes == null) return;
        trace.trafficPlane = IngestTraceHelper.attr(attributes, TraceAttribute.GATEWAY_TRAFFIC_PLANE);
        trace.routingPool = IngestTraceHelper.attr(attributes, TraceAttribute.GATEWAY_ROUTING_POOL);
        trace.requestedPool = IngestTraceHelper.attr(attributes, TraceAttribute.GATEWAY_REQUESTED_POOL);
        trace.crossPoolFallback = crossPoolFallback(attributes);
        trace.fallbackReason = IngestTraceHelper.attr(attributes, TraceAttribute.GATEWAY_FALLBACK_REASON);
    }

    /** Null when the attribute is absent, so an unrecorded call never reads as "did not cross pools". */
    static Boolean crossPoolFallback(Map<String, String> attributes) {
        var value = IngestTraceHelper.attr(attributes, TraceAttribute.GATEWAY_CROSS_POOL_FALLBACK);
        if (value == null) return null;
        return "true".equalsIgnoreCase(value) ? Boolean.TRUE : Boolean.FALSE;
    }

    private TraceRoutingFields() {
    }
}
