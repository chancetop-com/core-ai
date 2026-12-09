package ai.core.server.web;

import ai.core.api.server.async.AdminKafkaConfigView;
import ai.core.api.server.async.AdminKafkaMaintenanceMessages;
import ai.core.api.server.async.AdminKafkaStatusView;
import ai.core.api.server.async.AdminKafkaWebService;
import ai.core.api.server.async.TestAdminKafkaRequest;
import ai.core.api.server.async.TestAdminKafkaResponse;
import ai.core.api.server.async.UpdateAdminKafkaConfigRequest;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.async.kafka.AdminKafkaService;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.web.auth.AuthContext;
import core.framework.inject.Inject;
import core.framework.log.ActionLogContext;
import core.framework.web.WebContext;
import core.framework.web.exception.ForbiddenException;

/**
 * Admin HTTP controller for {@link AdminKafkaWebService}. Enforces both RBAC
 * {@code system.manage} and internal non-API principal identity.
 *
 * @author xander
 */
@PermissionsRequired(PermissionCodes.SYSTEM_MANAGE)
public class AdminKafkaWebServiceImpl implements AdminKafkaWebService {
    @Inject
    WebContext webContext;
    @Inject
    PermissionService permissionService;
    @Inject
    AdminKafkaService adminKafkaService;

    @Override
    public AdminKafkaConfigView getConfig() {
        requireInternalSystemAdmin();
        return adminKafkaService.getConfig();
    }

    @Override
    public AdminKafkaConfigView updateConfig(UpdateAdminKafkaConfigRequest request) {
        var actorId = requireInternalSystemAdmin();
        ActionLogContext.put("actor_id", actorId);
        return adminKafkaService.updateConfig(request, actorId);
    }

    @Override
    public TestAdminKafkaResponse testConnection(TestAdminKafkaRequest request) {
        requireInternalSystemAdmin();
        return adminKafkaService.testConnection(request);
    }

    @Override
    public AdminKafkaStatusView status() {
        requireInternalSystemAdmin();
        return adminKafkaService.status();
    }

    @Override
    public AdminKafkaMaintenanceMessages.ListBlockedOutboxResponse listBlockedOutbox(
            AdminKafkaMaintenanceMessages.LimitQueryRequest request) {
        requireInternalSystemAdmin();
        int limit = request != null && request.limit != null ? request.limit : 50;
        return adminKafkaService.listBlockedOutbox(limit);
    }

    @Override
    public AdminKafkaMaintenanceMessages.RedriveOutboxResponse redriveOutbox(
            AdminKafkaMaintenanceMessages.RedriveOutboxRequest request) {
        var actorId = requireInternalSystemAdmin();
        ActionLogContext.put("actor_id", actorId);
        return adminKafkaService.redriveOutbox(request);
    }

    @Override
    public AdminKafkaMaintenanceMessages.ListQuarantinedInboxResponse listQuarantinedInbox(
            AdminKafkaMaintenanceMessages.LimitQueryRequest request) {
        requireInternalSystemAdmin();
        int limit = request != null && request.limit != null ? request.limit : 50;
        return adminKafkaService.listQuarantinedInbox(limit);
    }

    private String requireInternalSystemAdmin() {
        var userId = AuthContext.userId(webContext);
        if (userId == null || !permissionService.hasInternalPermission(userId, PermissionCodes.SYSTEM_MANAGE)) {
            throw new ForbiddenException("internal system administrator required");
        }
        return userId;
    }
}
