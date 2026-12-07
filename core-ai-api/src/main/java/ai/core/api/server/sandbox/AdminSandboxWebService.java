package ai.core.api.server.sandbox;

import core.framework.api.web.service.DELETE;
import core.framework.api.web.service.GET;
import core.framework.api.web.service.POST;
import core.framework.api.web.service.Path;
import core.framework.api.web.service.PathParam;

/**
 * @author xander
 */
public interface AdminSandboxWebService {
    @GET
    @Path("/api/admin/sandboxes/overview")
    AdminSandboxOverviewView overview();

    @GET
    @Path("/api/admin/sandboxes")
    AdminSandboxListView list(ListAdminSandboxesRequest request);

    @GET
    @Path("/api/admin/sandboxes/events")
    AdminSandboxEventListView events(ListAdminSandboxEventsRequest request);

    @GET
    @Path("/api/admin/sandboxes/:id")
    AdminSandboxDetailView detail(@PathParam("id") String id);

    @GET
    @Path("/api/admin/sandboxes/:id/logs")
    AdminSandboxLogsView logs(@PathParam("id") String id, GetAdminSandboxLogsRequest request);

    @POST
    @Path("/api/admin/sandboxes/:id/snapshot")
    AdminSandboxActionResultView captureSnapshot(@PathParam("id") String id);

    @POST
    @Path("/api/admin/sandboxes/:id/renew")
    AdminSandboxActionResultView renew(@PathParam("id") String id, RenewAdminSandboxRequest request);

    @DELETE
    @Path("/api/admin/sandboxes/:id")
    AdminSandboxActionResultView delete(@PathParam("id") String id, DeleteAdminSandboxRequest request);

    @POST
    @Path("/api/admin/sandboxes/prune-orphans")
    AdminSandboxPruneResultView pruneOrphans(PruneAdminSandboxesRequest request);
}
