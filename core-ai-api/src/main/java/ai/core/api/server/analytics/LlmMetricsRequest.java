package ai.core.api.server.analytics;

import core.framework.api.web.service.QueryParam;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class LlmMetricsRequest {
    /** Rolling window size in minutes ending now; ignored when from and to are given. Capped at 7 days. */
    @QueryParam(name = "minutes")
    public Integer minutes;

    /** Explicit window start; must be paired with to and takes precedence over minutes. */
    @QueryParam(name = "from")
    public ZonedDateTime from;

    /** Explicit window end (exclusive); must be paired with from and be after it. */
    @QueryParam(name = "to")
    public ZonedDateTime to;

    /** Bucket width in minutes; null means one minute, widened automatically when the window would need too many points. */
    @QueryParam(name = "bucket_minutes")
    public Integer bucketMinutes;
}
