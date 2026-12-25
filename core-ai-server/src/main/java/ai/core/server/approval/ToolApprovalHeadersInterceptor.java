package ai.core.server.approval;

import core.framework.web.Interceptor;
import core.framework.web.Invocation;
import core.framework.web.Response;

/**
 * Adds strict no-referrer and no-store security headers on approval API responses.
 *
 * @author Stephen
 */
public class ToolApprovalHeadersInterceptor implements Interceptor {
    @Override
    public Response intercept(Invocation invocation) throws Exception {
        var response = invocation.proceed();
        var path = invocation.context().request().path();
        if (path != null && (path.startsWith("/api/approvals") || path.endsWith("/approvals"))) {
            response.header("Referrer-Policy", "no-referrer");
            response.header("Cache-Control", "no-store, max-age=0");
            response.header("X-Robots-Tag", "noindex, nofollow");
        }
        return response;
    }
}
