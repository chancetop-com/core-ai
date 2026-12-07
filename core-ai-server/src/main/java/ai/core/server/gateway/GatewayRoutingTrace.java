package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.trace.TraceAttribute;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;

import java.util.List;

/**
 * The routing decision a gateway call was actually served by, projected onto span attributes so a trace
 * shows which plane and pool answered it and whether it crossed pools.
 *
 * @author stephen
 */
record GatewayRoutingTrace(String plane, String pool, String requestedPool, boolean crossPoolFallback,
                           String fallbackReason) {
    private static final AttributeKey<String> TRAFFIC_PLANE = AttributeKey.stringKey(TraceAttribute.GATEWAY_TRAFFIC_PLANE);
    private static final AttributeKey<String> ROUTING_POOL = AttributeKey.stringKey(TraceAttribute.GATEWAY_ROUTING_POOL);
    private static final AttributeKey<String> REQUESTED_POOL = AttributeKey.stringKey(TraceAttribute.GATEWAY_REQUESTED_POOL);
    private static final AttributeKey<String> CROSS_POOL_FALLBACK = AttributeKey.stringKey(TraceAttribute.GATEWAY_CROSS_POOL_FALLBACK);
    private static final AttributeKey<String> FALLBACK_REASON = AttributeKey.stringKey(TraceAttribute.GATEWAY_FALLBACK_REASON);

    /**
     * Routing of one planned attempt. {@code requestedPool} and {@code fallbackReason} are only meaningful
     * when the attempt itself came from an overflow pool; a plan-level reason (missing model routed straight
     * to the overflow pool) wins over the failure that pushed the call there.
     */
    static GatewayRoutingTrace of(GatewayTrafficPlane plane, PlannedAttempt attempt, List<String> primaryPools,
                                   String planOverflowReason, String failureReason) {
        var crossPool = attempt.crossPoolOverflow();
        return new GatewayRoutingTrace(plane.wireName(), poolOrDefault(attempt.pool()),
                crossPool ? firstPool(primaryPools) : null, crossPool,
                crossPool ? reasonOrNull(planOverflowReason, failureReason) : null);
    }

    /** Routing of a call served by the legacy (policy inactive) path: no pool planning, no overflow. */
    static GatewayRoutingTrace legacy(GatewayTrafficPlane plane, String providerPool) {
        return new GatewayRoutingTrace(plane.wireName(), poolOrDefault(providerPool), null, false, null);
    }

    void apply(Span span) {
        if (span == null) return;
        span.setAttribute(TRAFFIC_PLANE, plane);
        span.setAttribute(ROUTING_POOL, pool);
        if (crossPoolFallback) {
            span.setAttribute(CROSS_POOL_FALLBACK, Boolean.TRUE.toString());
            if (requestedPool != null) span.setAttribute(REQUESTED_POOL, requestedPool);
            if (fallbackReason != null) span.setAttribute(FALLBACK_REASON, fallbackReason);
        }
    }

    void apply(SpanBuilder builder) {
        if (builder == null) return;
        builder.setAttribute(TRAFFIC_PLANE, plane);
        builder.setAttribute(ROUTING_POOL, pool);
        if (crossPoolFallback) {
            builder.setAttribute(CROSS_POOL_FALLBACK, Boolean.TRUE.toString());
            if (requestedPool != null) builder.setAttribute(REQUESTED_POOL, requestedPool);
            if (fallbackReason != null) builder.setAttribute(FALLBACK_REASON, fallbackReason);
        }
    }

    private static String poolOrDefault(String configured) {
        return GatewaySupport.hasText(configured) ? configured : GatewayRoutingConstants.POOL_DEFAULT;
    }

    private static String firstPool(List<String> pools) {
        return pools == null || pools.isEmpty() ? null : pools.getFirst();
    }

    private static String reasonOrNull(String planOverflowReason, String failureReason) {
        if (GatewaySupport.hasText(planOverflowReason)) return planOverflowReason;
        return GatewaySupport.hasText(failureReason) ? failureReason : null;
    }
}
