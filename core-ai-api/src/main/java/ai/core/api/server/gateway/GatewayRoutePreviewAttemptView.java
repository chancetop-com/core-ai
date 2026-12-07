package ai.core.api.server.gateway;

import core.framework.api.json.Property;

/**
 * One candidate in a previewed attempt chain.
 *
 * @author stephen
 */
public class GatewayRoutePreviewAttemptView {
    @Property(name = "order")
    public Integer order;

    @Property(name = "pool")
    public String pool;

    @Property(name = "providerId")
    public String providerId;

    @Property(name = "providerName")
    public String providerName;

    @Property(name = "modelId")
    public String modelId;

    @Property(name = "upstreamModel")
    public String upstreamModel;

    /** LEGACY, PRIMARY_POOL, IN_POOL_FALLBACK_MODEL, CROSS_POOL_OVERFLOW or MISSING_MODEL_DIRECT. */
    @Property(name = "stage")
    public String stage;

    @Property(name = "crossPoolOverflow")
    public Boolean crossPoolOverflow;
}
