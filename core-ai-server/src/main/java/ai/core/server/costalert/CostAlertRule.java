package ai.core.server.costalert;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * Cost alert rule. Evaluated by CostAlertJob against daily trace aggregates.
 *
 * @author stephen
 */
public class CostAlertRule {
    public String id;

    @NotNull
    public String name;

    @NotNull
    public Boolean enabled = Boolean.TRUE;

    @NotNull
    public CostAlertMetric metric;

    @NotNull
    public CostAlertScope scope;

    /**
     * user id or agent id for scoped rules; empty string for global scope
     * (kept non-null so the unique event index works without partial filters).
     */
    @NotNull
    public String scopeValue = "";

    @NotNull
    public Double threshold;

    /**
     * JSON array of notification targets:
     * [{"type":"notification","userId":"..."},{"type":"channel","channelId":"...","recipient":"..."}]
     */
    @NotNull
    public String targets;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime updatedAt;
}
