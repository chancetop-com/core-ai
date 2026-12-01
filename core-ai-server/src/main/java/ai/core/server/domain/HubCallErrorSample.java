package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * Deduplicated error sample stored inside an aggregated sandbox job {@link HubCall}.
 *
 * @author stephen
 */
public class HubCallErrorSample {
    public String signature;
    public String argsHash;
    public String argsPreview;
    public String errorMessage;
    public ZonedDateTime firstOccurredAt;
    public ZonedDateTime lastOccurredAt;
    public Long count;
}
