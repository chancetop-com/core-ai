package ai.core.server.trace;

/**
 * Trace attribute keys shared by the gateway (producer) and the ingest/analytics path (consumer).
 *
 * @author stephen
 */
public final class TraceAttribute {
    // Set by the gateway on the LLM span: the provider that actually served the call. Analytics and
    // pricing prefer it over the model alias when an alias is registered on several providers.
    public static final String GATEWAY_PROVIDER_ID = "gateway.provider.id";

    // Set on the LLM span by whoever knows the real serving model: the gateway on the server path
    // (gateway model id of the attempt that succeeded after failover) or the client engine on the
    // CLI/desktop path (the model the upstream reported in its response). It differs from the
    // requested alias only when an attempt failed over or an alias maps to a renamed upstream.
    // Pricing and the trace UI prefer it over the alias.
    public static final String GEN_AI_RESOLVED_MODEL = "gen_ai.resolved_model";

    // Traffic plane the request belonged to: "external" (developer traffic through the gateway proxy or the
    // CLI channel) or "agent" (server-side agent runtime). Written by the gateway on every LLM span.
    public static final String GATEWAY_TRAFFIC_PLANE = "gateway.traffic.plane";

    // Pool that actually served the call: "coding", "official", another configured pool, or "default" when
    // the provider has no pool configured.
    public static final String GATEWAY_ROUTING_POOL = "gateway.routing.pool";

    // The pool the request started in, written only when the call crossed pools.
    public static final String GATEWAY_REQUESTED_POOL = "gateway.requested_pool";

    // "true" when the serving attempt came from an overflow pool (quota/outage overflow or a
    // missing-model direct route), absent otherwise.
    public static final String GATEWAY_CROSS_POOL_FALLBACK = "gateway.cross_pool_fallback";

    // Why the call crossed pools: quota_429 | quota_body | outage | missing_model_direct.
    public static final String GATEWAY_FALLBACK_REASON = "gateway.fallback_reason";

    // Id the provider assigned to the completion (OpenAI/DeepSeek body id, Anthropic message id).
    public static final String GEN_AI_RESPONSE_ID = "gen_ai.response.id";

    // Request id from the provider's response headers (x-request-id / request-id / apim-request-id).
    // This is the handle a provider's support team asks for when investigating a slow or failed call.
    public static final String PROVIDER_REQUEST_ID = "provider.request_id";

    private TraceAttribute() {
    }
}
