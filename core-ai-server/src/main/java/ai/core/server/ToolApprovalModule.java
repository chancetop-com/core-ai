package ai.core.server;

import ai.core.api.server.ToolApprovalWebService;
import ai.core.server.approval.ToolApprovalHeadersInterceptor;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.approval.ToolApprovalWebServiceImpl;
import ai.core.server.async.AsyncInvocationStore;
import core.framework.module.Module;

/**
 * Wires the host-agnostic {@link ToolApprovalService} and authenticated HTTP approval API.
 *
 * @author Stephen
 */
public class ToolApprovalModule extends Module {
    @Override
    protected void initialize() {
        var service = bind(ToolApprovalService.class);
        service.setAsyncInvocationStore(bean(AsyncInvocationStore.class));
        http().intercept(bind(ToolApprovalHeadersInterceptor.class));
        api().service(ToolApprovalWebService.class, bind(ToolApprovalWebServiceImpl.class));
        log().maskFields("token", "auth_url", "approval_token");
    }
}
