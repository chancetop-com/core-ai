package ai.core.server.web;

import ai.core.api.server.async.AsyncInvocationAcceptedResponse;
import ai.core.api.server.async.AsyncInvocationRequest;
import ai.core.api.server.async.AsyncInvocationWebService;
import ai.core.api.server.async.AsyncRunView;
import ai.core.api.server.async.ListAsyncRunsRequest;
import ai.core.api.server.async.ListAsyncRunsResponse;
import ai.core.server.async.AsyncInvocationService;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.web.auth.AuthContext;
import core.framework.inject.Inject;
import core.framework.log.ActionLogContext;
import core.framework.web.WebContext;

/**
 * HTTP endpoint adapter for {@link AsyncInvocationWebService}.
 *
 * @author xander
 */
@PermissionsRequired(PermissionCodes.AGENT_VIEW)
public class AsyncInvocationWebServiceImpl implements AsyncInvocationWebService {
    private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    @Inject
    WebContext webContext;
    @Inject
    AsyncInvocationService asyncInvocationService;

    @Override
    public AsyncInvocationAcceptedResponse submit(AsyncInvocationRequest request) {
        var userId = AuthContext.userId(webContext);
        var delegatorId = AuthContext.delegatorUserId(webContext);
        var idempotencyKey = webContext.request().header(IDEMPOTENCY_KEY_HEADER).orElse(null);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("target_id", request.targetId);
        ActionLogContext.put("target_name", request.targetName);
        return asyncInvocationService.submit(request, idempotencyKey, userId, delegatorId);
    }

    @Override
    public ListAsyncRunsResponse list(ListAsyncRunsRequest request) {
        var userId = AuthContext.userId(webContext);
        var delegatorId = AuthContext.delegatorUserId(webContext);
        return asyncInvocationService.list(request, userId, delegatorId);
    }

    @Override
    public AsyncRunView getByRunId(String runId) {
        var userId = AuthContext.userId(webContext);
        var delegatorId = AuthContext.delegatorUserId(webContext);
        ActionLogContext.put("run_id", runId);
        return asyncInvocationService.getByRunId(runId, userId, delegatorId);
    }

    @Override
    public AsyncRunView getByRequestId(String requestId) {
        var userId = AuthContext.userId(webContext);
        var delegatorId = AuthContext.delegatorUserId(webContext);
        ActionLogContext.put("request_id", requestId);
        return asyncInvocationService.getByRequestId(requestId, userId, delegatorId);
    }

    @Override
    public AsyncRunView cancel(String runId) {
        var userId = AuthContext.userId(webContext);
        var delegatorId = AuthContext.delegatorUserId(webContext);
        ActionLogContext.put("run_id", runId);
        return asyncInvocationService.cancel(runId, userId, delegatorId);
    }
}
