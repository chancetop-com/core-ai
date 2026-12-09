package ai.core.api.server.async;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Multi-pod convergence and queue backlog view for the Admin Kafka panel.
 *
 * @author xander
 */
public class AdminKafkaStatusView {
    @NotNull
    @Property(name = "desired_revision")
    public Long desiredRevision;

    @NotNull
    @Property(name = "enabled")
    public Boolean enabled;

    @NotNull
    @Property(name = "inbound_enabled")
    public Boolean inboundEnabled;

    @NotNull
    @Property(name = "outbound_enabled")
    public Boolean outboundEnabled;

    @NotNull
    @Property(name = "pods")
    public List<PodStatus> pods;

    @NotNull
    @Property(name = "outbox_pending_count")
    public Long outboxPendingCount;

    @NotNull
    @Property(name = "outbox_blocked_count")
    public Long outboxBlockedCount;

    @Property(name = "outbox_oldest_pending_age_seconds")
    public Long outboxOldestPendingAgeSeconds;

    @NotNull
    @Property(name = "inbox_quarantined_count")
    public Long inboxQuarantinedCount;

    @NotNull
    @Property(name = "queued_invocation_count")
    public Long queuedInvocationCount;

    @NotNull
    @Property(name = "running_invocation_count")
    public Long runningInvocationCount;

    public static class PodStatus {
        @NotNull
        @Property(name = "pod_instance")
        public String podInstance;

        @NotNull
        @Property(name = "desired_revision")
        public Long desiredRevision;

        @NotNull
        @Property(name = "applied_revision")
        public Long appliedRevision;

        @NotNull
        @Property(name = "inbound_phase")
        public String inboundPhase;

        @NotNull
        @Property(name = "outbound_phase")
        public String outboundPhase;

        @Property(name = "safe_error_code")
        public String safeErrorCode;

        @Property(name = "heartbeat_at")
        public ZonedDateTime heartbeatAt;
    }
}
