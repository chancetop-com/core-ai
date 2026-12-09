package ai.core.api.server.async;

import core.framework.api.web.service.GET;
import core.framework.api.web.service.POST;
import core.framework.api.web.service.PUT;
import core.framework.api.web.service.Path;

/**
 * Admin control plane API for configuring, testing, monitoring, and maintaining the global
 * asynchronous Kafka transport.
 *
 * @author xander
 */
public interface AdminKafkaWebService {
    @GET
    @Path("/api/admin/async/kafka")
    AdminKafkaConfigView getConfig();

    @PUT
    @Path("/api/admin/async/kafka")
    AdminKafkaConfigView updateConfig(UpdateAdminKafkaConfigRequest request);

    @POST
    @Path("/api/admin/async/kafka/test")
    TestAdminKafkaResponse testConnection(TestAdminKafkaRequest request);

    @GET
    @Path("/api/admin/async/kafka/status")
    AdminKafkaStatusView status();

    @GET
    @Path("/api/admin/async/outbox/blocked")
    AdminKafkaMaintenanceMessages.ListBlockedOutboxResponse listBlockedOutbox(
            AdminKafkaMaintenanceMessages.LimitQueryRequest request);

    @POST
    @Path("/api/admin/async/outbox/redrive")
    AdminKafkaMaintenanceMessages.RedriveOutboxResponse redriveOutbox(
            AdminKafkaMaintenanceMessages.RedriveOutboxRequest request);

    @GET
    @Path("/api/admin/async/inbox/quarantine")
    AdminKafkaMaintenanceMessages.ListQuarantinedInboxResponse listQuarantinedInbox(
            AdminKafkaMaintenanceMessages.LimitQueryRequest request);
}
