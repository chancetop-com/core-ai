package ai.core.api.server.yearreview;

import core.framework.api.web.service.GET;
import core.framework.api.web.service.Path;
import core.framework.api.web.service.PathParam;

/**
 * The signed-in person's own year in review. No path or parameter names a user, so nobody can ask for someone else's.
 *
 * @author Xander
 */
public interface YearReviewWebService {
    @GET
    @Path("/api/user/year-review/:year")
    YearReviewView get(@PathParam("year") Integer year, GetYearReviewRequest request);

    /** For waiting on a pending letter: reads one stored row and counts nothing. */
    @GET
    @Path("/api/user/year-review/:year/letter")
    GetYearReviewLetterResponse letter(@PathParam("year") Integer year);
}
