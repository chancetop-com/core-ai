package ai.core.api.server.share;

import core.framework.api.http.HTTPStatus;
import core.framework.api.web.service.GET;
import core.framework.api.web.service.POST;
import core.framework.api.web.service.Path;
import core.framework.api.web.service.PathParam;
import core.framework.api.web.service.ResponseStatus;

/**
 * Authenticated cross-user session share fork endpoints. Strictly requires a human login session.
 *
 * @author xander
 */
public interface SessionShareForkWebService {
    @GET
    @Path("/api/session-shares/:token/fork-preview")
    ShareForkPreviewResponse preview(@PathParam("token") String token);

    @POST
    @Path("/api/session-shares/:token/fork")
    @ResponseStatus(HTTPStatus.CREATED)
    ForkSharedSessionResponse fork(@PathParam("token") String token, ForkSharedSessionRequest request);
}
