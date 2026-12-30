package ai.core.server.gateway;

import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.web.auth.AuthContext;
import core.framework.http.HTTPMethod;
import core.framework.web.Interceptor;
import core.framework.web.Invocation;
import core.framework.web.Response;

/**
 * Refuses gateway calls of a user who reached the daily spending limit with 429. Matches every POST below the
 * gateway path, so an endpoint added later is covered without further wiring; only counting tokens is free. Streams never get here, see
 * {@link GatewaySpendingGuard}.
 *
 * @author Xander
 */
public class GatewaySpendingInterceptor implements Interceptor {
    private static final String GATEWAY_PATH = "/api/gateway/v1/";
    private static final String COUNT_TOKENS_PATH = "/api/gateway/v1/messages/count_tokens";

    static boolean costsMoney(HTTPMethod method, String path) {
        return method == HTTPMethod.POST && path.startsWith(GATEWAY_PATH) && !COUNT_TOKENS_PATH.equals(path);
    }

    private final ApiUserQuotaService apiUserQuotaService;

    public GatewaySpendingInterceptor(ApiUserQuotaService apiUserQuotaService) {
        this.apiUserQuotaService = apiUserQuotaService;
    }

    @Override
    public Response intercept(Invocation invocation) throws Exception {
        var request = invocation.context().request();
        if (costsMoney(request.method(), request.path())) {
            apiUserQuotaService.checkCostQuota(AuthContext.userId(invocation.context()));
        }
        return invocation.proceed();
    }
}
