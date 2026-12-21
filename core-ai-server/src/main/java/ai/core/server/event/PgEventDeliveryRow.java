package ai.core.server.event;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * PostgreSQL row view for {@code app.event_deliveries}.
 *
 * @author stephen
 */
public class PgEventDeliveryRow {
    @Column(name = "delivery_id")
    public String deliveryId;

    @Column(name = "subscription_id")
    public String subscriptionId;

    @Column(name = "event_id")
    public String eventId;

    @Column(name = "event_subject_seq")
    public Long eventSubjectSeq;

    @Column(name = "state")
    public String state;

    @Column(name = "attempts")
    public Integer attempts;

    @Column(name = "root_correlation_id")
    public String rootCorrelationId;

    @Column(name = "causal_depth")
    public Integer causalDepth;

    @Column(name = "available_at")
    public ZonedDateTime availableAt;

    @Column(name = "lease_until")
    public ZonedDateTime leaseUntil;

    @Column(name = "owner_instance")
    public String ownerInstance;

    @Column(name = "trigger_kind")
    public String triggerKind;

    @Column(name = "trigger_ref")
    public String triggerRef;

    @Column(name = "consumed_at")
    public ZonedDateTime consumedAt;

    @Column(name = "enqueued_at")
    public ZonedDateTime enqueuedAt;

    @Column(name = "last_error")
    public String lastError;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;

    @Column(name = "dispatched_at")
    public ZonedDateTime dispatchedAt;
}
