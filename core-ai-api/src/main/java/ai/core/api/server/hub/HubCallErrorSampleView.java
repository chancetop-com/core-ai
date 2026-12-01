package ai.core.api.server.hub;

import core.framework.api.json.Property;

import java.time.ZonedDateTime;

/**
 * Deduplicated error sample recorded inside an aggregated sandbox job {@link HubCallView}.
 *
 * @author stephen
 */
public class HubCallErrorSampleView {
    @Property(name = "signature")
    public String signature;

    @Property(name = "argsHash")
    public String argsHash;

    @Property(name = "argsPreview")
    public String argsPreview;

    @Property(name = "errorMessage")
    public String errorMessage;

    @Property(name = "firstOccurredAt")
    public ZonedDateTime firstOccurredAt;

    @Property(name = "lastOccurredAt")
    public ZonedDateTime lastOccurredAt;

    @Property(name = "count")
    public Long count;
}
