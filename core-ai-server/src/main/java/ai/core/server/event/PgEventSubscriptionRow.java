package ai.core.server.event;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * PostgreSQL row view for {@code app.event_subscriptions}.
 *
 * @author stephen
 */
public class PgEventSubscriptionRow {
    @Column(name = "subscription_id")
    public String subscriptionId;

    @Column(name = "subscriber_kind")
    public String subscriberKind;

    @Column(name = "subscriber_id")
    public String subscriberId;

    @Column(name = "owner_user_id")
    public String ownerUserId;

    @Column(name = "target_subject_type")
    public String targetSubjectType;

    @Column(name = "target_subject_id")
    public String targetSubjectId;

    @Column(name = "event_types")
    public String eventTypes;

    @Column(name = "filter")
    public String filter;

    @Column(name = "mode")
    public String mode;

    @Column(name = "instruction")
    public String instruction;

    @Column(name = "original_task")
    public String originalTask;

    @Column(name = "notify_on_expiry")
    public Boolean notifyOnExpiry;

    @Column(name = "state")
    public String state;

    @Column(name = "causation_depth")
    public Integer causationDepth;

    @Column(name = "root_correlation_id")
    public String rootCorrelationId;

    @Column(name = "after_seq")
    public Long afterSeq;

    @Column(name = "last_matched_seq")
    public Long lastMatchedSeq;

    @Column(name = "idempotency_key")
    public String idempotencyKey;

    @Column(name = "created_by_run_id")
    public String createdByRunId;

    @Column(name = "matched_event_id")
    public String matchedEventId;

    @Column(name = "matched_at")
    public ZonedDateTime matchedAt;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;

    @Column(name = "expires_at")
    public ZonedDateTime expiresAt;

    @Column(name = "updated_at")
    public ZonedDateTime updatedAt;
}
