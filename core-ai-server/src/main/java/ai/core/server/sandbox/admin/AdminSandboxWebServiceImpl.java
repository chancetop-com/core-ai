package ai.core.server.sandbox.admin;

import ai.core.api.server.sandbox.AdminSandboxActionResultView;
import ai.core.api.server.sandbox.AdminSandboxDetailView;
import ai.core.api.server.sandbox.AdminSandboxEventListView;
import ai.core.api.server.sandbox.AdminSandboxListView;
import ai.core.api.server.sandbox.AdminSandboxLogsView;
import ai.core.api.server.sandbox.AdminSandboxOverviewView;
import ai.core.api.server.sandbox.AdminSandboxPruneResultView;
import ai.core.api.server.sandbox.AdminSandboxWebService;
import ai.core.api.server.sandbox.DeleteAdminSandboxRequest;
import ai.core.api.server.sandbox.GetAdminSandboxLogsRequest;
import ai.core.api.server.sandbox.ListAdminSandboxEventsRequest;
import ai.core.api.server.sandbox.ListAdminSandboxesRequest;
import ai.core.api.server.sandbox.PruneAdminSandboxesRequest;
import ai.core.api.server.sandbox.RenewAdminSandboxRequest;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.web.auth.AuthContext;
import core.framework.inject.Inject;
import core.framework.web.WebContext;

/**
 * @author xander
 */
@PermissionsRequired(PermissionCodes.SYSTEM_MANAGE)
public class AdminSandboxWebServiceImpl implements AdminSandboxWebService {
    @Inject
    WebContext webContext;
    @Inject
    AdminSandboxService adminSandboxService;

    @Override
    public AdminSandboxOverviewView overview() {
        return adminSandboxService.overview();
    }

    @Override
    public AdminSandboxListView list(ListAdminSandboxesRequest request) {
        return adminSandboxService.list(request);
    }

    @Override
    public AdminSandboxEventListView events(ListAdminSandboxEventsRequest request) {
        return adminSandboxService.events(request);
    }

    @Override
    public AdminSandboxDetailView detail(String id) {
        return adminSandboxService.detail(id);
    }

    @Override
    public AdminSandboxLogsView logs(String id, GetAdminSandboxLogsRequest request) {
        return adminSandboxService.logs(id, request, AuthContext.userId(webContext));
    }

    @Override
    public AdminSandboxActionResultView captureSnapshot(String id) {
        return adminSandboxService.captureSnapshot(id, AuthContext.userId(webContext));
    }

    @Override
    public AdminSandboxActionResultView renew(String id, RenewAdminSandboxRequest request) {
        return adminSandboxService.renew(id, request, AuthContext.userId(webContext));
    }

    @Override
    public AdminSandboxActionResultView delete(String id, DeleteAdminSandboxRequest request) {
        return adminSandboxService.delete(id, request, AuthContext.userId(webContext));
    }

    @Override
    public AdminSandboxPruneResultView pruneOrphans(PruneAdminSandboxesRequest request) {
        return adminSandboxService.pruneOrphans(request, AuthContext.userId(webContext));
    }
}
