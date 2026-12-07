package ai.core.api.server.sandbox;

import core.framework.api.json.Property;

import java.util.Map;

/**
 * @author xander
 */
public class AdminSandboxOverviewView {
    @Property(name = "enabled")
    public Boolean enabled;

    @Property(name = "providerType")
    public String providerType;

    @Property(name = "claimsLive")
    public Integer claimsLive;

    @Property(name = "directCrsLive")
    public Integer directCrsLive;

    @Property(name = "podsLive")
    public Integer podsLive;

    @Property(name = "bindingsTotal")
    public Integer bindingsTotal;

    @Property(name = "orphansTotal")
    public Integer orphansTotal;

    @Property(name = "danglingBindingsTotal")
    public Integer danglingBindingsTotal;

    @Property(name = "warmPoolReady")
    public Integer warmPoolReady;

    @Property(name = "warmPoolDesired")
    public Integer warmPoolDesired;

    @Property(name = "createsTotal")
    public Long createsTotal;

    @Property(name = "createsFailedTotal")
    public Long createsFailedTotal;

    @Property(name = "evictedTotal")
    public Long evictedTotal;

    @Property(name = "rejectedTotal")
    public Long rejectedTotal;

    @Property(name = "oomCount24h")
    public Long oomCount24h;

    @Property(name = "replacedCount24h")
    public Long replacedCount24h;

    @Property(name = "evictedOrScheduledFailed24h")
    public Long evictedOrScheduledFailed24h;

    @Property(name = "snapshotFailed24h")
    public Long snapshotFailed24h;

    @Property(name = "failuresByCode24h")
    public Map<String, Long> failuresByCode24h;
}
