package ai.core.api.server.gateway;

import core.framework.api.json.Property;

import java.util.List;

/**
 * The attempt chain a plane would plan for one model and endpoint, without issuing any upstream call.
 *
 * @author stephen
 */
public class GatewayRoutePreviewView {
    @Property(name = "plane")
    public String plane;

    @Property(name = "model")
    public String model;

    @Property(name = "endpoint")
    public String endpoint;

    /** False while the routing policy is disabled: every attempt then comes from the legacy path. */
    @Property(name = "policyActive")
    public Boolean policyActive;

    @Property(name = "primaryPools")
    public List<String> primaryPools;

    /**
     * Ordered attempts the executor would try, primary chain first then overflow. Candidates whose
     * provider/model is cooled down or in quota cooldown are already excluded by the planner, so the list is
     * exactly what a request arriving now would walk.
     */
    @Property(name = "attempts")
    public List<GatewayRoutePreviewAttemptView> attempts;

    /**
     * Why overflow candidates were planned, or null when the plan has none. One of quota_429, quota_body,
     * outage or missing_model_direct.
     */
    @Property(name = "overflowReason")
    public String overflowReason;

    /** True when the preview ran with overflow candidates excluded. */
    @Property(name = "overflowSuppressed")
    public Boolean overflowSuppressed;
}
