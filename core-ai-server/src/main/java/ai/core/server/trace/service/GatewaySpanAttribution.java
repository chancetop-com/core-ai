package ai.core.server.trace.service;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.gateway.GatewayRoutingEngine;
import ai.core.server.gateway.GatewayTrafficPlane;
import ai.core.server.trace.TraceAttribute;
import ai.core.server.trace.web.ingest.IngestSpanRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;

/**
 * Attributes client-reported LLM spans to the gateway route that served them.
 *
 * <p>CLI/desktop LLM spans go through the proxy without a server span, so they never carry the serving
 * provider; the route is resolved from the plane client traffic belongs to. Only an unambiguous route is
 * attributed: when the plane can serve the model in more than one way (several providers in the pool, an
 * overflow candidate, a configured fallback model) the provider stays unset and the ambiguity is logged,
 * never guessed. Trace is a side channel: this never fails ingestion.
 *
 * @author stephen
 */
final class GatewaySpanAttribution {
    private static final Logger LOGGER = LoggerFactory.getLogger(GatewaySpanAttribution.class);

    static void attribute(GatewayRoutingEngine routingEngine, List<IngestSpanRequest> spans, String source) {
        // server-side and sandbox spans reach the store through OTLP with their own gateway attributes;
        // only client-reported spans need the registry lookup
        if (!"cli".equals(source) && !"desktop".equals(source)) return;
        for (var spanReq : spans) {
            if (!"LLM".equals(spanReq.type) || IngestTraceHelper.nonBlank(spanReq.model) == null) continue;
            if (IngestTraceHelper.attr(spanReq.attributes, TraceAttribute.GATEWAY_PROVIDER_ID) != null) continue;
            try {
                var resolution = routingEngine.uniqueRouteForPlane(spanReq.model, GatewayTrafficPlane.EXTERNAL);
                var route = resolution.route();
                if (route == null || route.provider() == null) {
                    if (resolution.routable()) {
                        LOGGER.warn("gateway provider attribution is ambiguous, leaving provider unset, model={}, traceId={}, spanId={}",
                            spanReq.model, spanReq.traceId, spanReq.spanId);
                    }
                    continue;
                }
                var providerId = IngestTraceHelper.nonBlank(route.provider().id);
                if (providerId == null) continue;
                var attributes = spanReq.attributes == null ? new HashMap<String, String>() : new HashMap<>(spanReq.attributes);
                attributes.put(TraceAttribute.GATEWAY_PROVIDER_ID, providerId);
                attributes.put(TraceAttribute.GATEWAY_TRAFFIC_PLANE, GatewayTrafficPlane.EXTERNAL.wireName());
                attributes.put(TraceAttribute.GATEWAY_ROUTING_POOL, pool(route.provider().pool));
                var upstreamModel = IngestTraceHelper.nonBlank(route.upstreamModel());
                if (upstreamModel != null && IngestTraceHelper.resolveResolvedModel(spanReq) == null) {
                    attributes.put(TraceAttribute.GEN_AI_RESOLVED_MODEL, upstreamModel);
                }
                spanReq.attributes = attributes;
            } catch (RuntimeException e) {
                LOGGER.warn("failed to attribute gateway provider, model={}", spanReq.model, e);
            }
        }
    }

    private static String pool(String configuredPool) {
        return configuredPool == null || configuredPool.isBlank()
            ? GatewayRoutingConstants.POOL_DEFAULT : configuredPool;
    }

    private GatewaySpanAttribution() {
    }
}
