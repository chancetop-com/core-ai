package ai.core.api.server.yearreview;

import core.framework.api.web.service.QueryParam;

/**
 * @author Xander
 */
public class GetYearReviewRequest {
    /** IANA id of the browser's time zone, e.g. Asia/Shanghai; an unknown id falls back to the server's default zone. */
    @QueryParam(name = "time_zone")
    public String timeZone;
}
