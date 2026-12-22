package ai.core.server.event;

import ai.core.event.DeliveryState;
import ai.core.event.EventDelivery;
import ai.core.event.EventEnvelope;
import ai.core.event.EventSubscription;
import ai.core.event.EventSubscriptionStore;
import ai.core.event.SubscriberKind;
import ai.core.event.SubscriptionMode;
import ai.core.event.SubscriptionState;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL implementation of {@link EventSubscriptionStore} backed by {@code app.event_subscriptions}.
 *
 * @author stephen
 */
public class PgEventSubscriptionStore implements EventSubscriptionStore {
    static final String TABLE = "app.event_subscriptions";
    private static final String COLUMNS = "subscription_id, subscriber_kind, subscriber_id, owner_user_id, "
            + "target_subject_type, target_subject_id, event_types::text AS event_types, filter::text AS filter, "
            + "mode, instruction, original_task, notify_on_expiry, state, causation_depth, root_correlation_id, "
            + "after_seq, last_matched_seq, idempotency_key, created_by_run_id, matched_event_id, matched_at, "
            + "created_at, expires_at, updated_at";
    private static final String SELECT = "SELECT " + COLUMNS + " FROM " + TABLE;

    static EventSubscription toSubscription(PgEventSubscriptionRow row) {
        return new EventSubscription(
                row.subscriptionId,
                SubscriberKind.valueOf(row.subscriberKind),
                row.subscriberId,
                row.ownerUserId,
                row.targetSubjectType,
                row.targetSubjectId,
                EventJsonCodec.fromStringListJson(row.eventTypes),
                EventJsonCodec.fromFilterJson(row.filter),
                SubscriptionMode.valueOf(row.mode),
                row.instruction,
                row.originalTask,
                Boolean.TRUE.equals(row.notifyOnExpiry),
                SubscriptionState.valueOf(row.state),
                row.causationDepth != null ? row.causationDepth : 0,
                row.rootCorrelationId,
                row.afterSeq != null ? row.afterSeq : 0L,
                row.lastMatchedSeq != null ? row.lastMatchedSeq : 0L,
                row.idempotencyKey,
                row.createdByRunId,
                row.matchedEventId,
                EventJsonCodec.toInstant(row.matchedAt),
                EventJsonCodec.toInstant(row.createdAt),
                EventJsonCodec.toInstant(row.expiresAt),
                EventJsonCodec.toInstant(row.updatedAt));
    }

    @Inject
    public Database database;

    @Override
    public EventSubscription insertIfAbsent(EventSubscription sub) {
        int inserted = database.execute(
                "INSERT INTO " + TABLE + " (subscription_id, subscriber_kind, subscriber_id, owner_user_id, "
                        + "target_subject_type, target_subject_id, event_types, filter, mode, instruction, "
                        + "original_task, notify_on_expiry, state, causation_depth, root_correlation_id, "
                        + "after_seq, last_matched_seq, idempotency_key, created_by_run_id, created_at, expires_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT (owner_user_id, idempotency_key) WHERE idempotency_key IS NOT NULL DO NOTHING",
                sub.subscriptionId(),
                sub.subscriberKind().name(),
                sub.subscriberId(),
                sub.ownerUserId(),
                sub.targetSubjectType(),
                sub.targetSubjectId(),
                EventJsonCodec.toJsonArray(sub.eventTypes()),
                EventJsonCodec.toJson(sub.filter()),
                sub.mode().name(),
                sub.instruction(),
                sub.originalTask(),
                sub.notifyOnExpiry(),
                sub.state().name(),
                sub.causationDepth(),
                sub.rootCorrelationId(),
                sub.afterSeq(),
                sub.lastMatchedSeq(),
                sub.idempotencyKey(),
                sub.createdByRunId(),
                EventJsonCodec.toZdt(sub.createdAt()),
                EventJsonCodec.toZdt(sub.expiresAt()),
                EventJsonCodec.toZdt(sub.updatedAt()));
        if (inserted == 0 && sub.idempotencyKey() != null) {
            return findByIdempotencyKey(sub.ownerUserId(), sub.idempotencyKey())
                    .orElseThrow(() -> new IllegalStateException("idempotent subscription missing after conflict, key=" + sub.idempotencyKey()));
        }
        return sub;
    }

    @Override
    public Optional<EventSubscription> get(String subscriptionId) {
        return database.selectOne(SELECT + " WHERE subscription_id = ?", PgEventSubscriptionRow.class, subscriptionId)
                .map(PgEventSubscriptionStore::toSubscription);
    }

    @Override
    public List<EventSubscription> listActiveForMatching(Instant now, int limit) {
        int effectiveLimit = limit <= 0 ? 100 : Math.min(limit, 500);
        return database.select(SELECT + " WHERE state = ? AND expires_at > ? ORDER BY created_at ASC LIMIT ?",
                PgEventSubscriptionRow.class, SubscriptionState.ACTIVE.name(), EventJsonCodec.toZdt(now), effectiveLimit)
                .stream().map(PgEventSubscriptionStore::toSubscription).toList();
    }

    @Override
    public List<EventEnvelope> listCandidateEvents(EventSubscription subscription, Instant now, int limit) {
        int effectiveLimit = limit <= 0 ? 32 : Math.min(limit, 200);
        var sql = "SELECT e.event_id, e.subject_type, e.subject_id, e.subject_seq, e.event_type, e.dedupe_key, "
                + "e.schema_version, e.payload::text AS payload, e.attributes::text AS attributes, "
                + "e.causal_depth, e.root_correlation_id, e.occurred_at, e.recorded_at "
                + "FROM " + TABLE + " s "
                + "JOIN " + PgEventStore.TABLE + " e "
                + "  ON e.subject_type = s.target_subject_type "
                + " AND e.subject_id = s.target_subject_id "
                + " AND e.subject_seq > GREATEST(s.after_seq, s.last_matched_seq) "
                + "WHERE s.subscription_id = ? AND s.state = ? AND s.expires_at > ? "
                + "  AND NOT EXISTS (SELECT 1 FROM " + PgEventDeliveryStore.TABLE + " d "
                + "                  WHERE d.subscription_id = s.subscription_id AND d.event_id = e.event_id) "
                + "ORDER BY e.subject_seq ASC LIMIT ?";
        return database.select(sql, PgEventLogRow.class,
                subscription.subscriptionId(), SubscriptionState.ACTIVE.name(), EventJsonCodec.toZdt(now), effectiveLimit)
                .stream().map(PgEventStore::toEnvelope).toList();
    }

    @Override
    public boolean matchOnceAndCreateDelivery(String subscriptionId, EventEnvelope event, EventDelivery delivery, Instant matchedAt) {
        var matchedZdt = EventJsonCodec.toZdt(matchedAt);
        try (var tx = database.beginTransaction()) {
            int updated = database.execute(
                    "UPDATE " + TABLE + " SET state = ?, matched_event_id = ?, matched_at = ?, "
                            + "last_matched_seq = ?, updated_at = ? "
                            + "WHERE subscription_id = ? AND state = ? AND expires_at > ?",
                    SubscriptionState.MATCHED.name(),
                    event.eventId(),
                    matchedZdt,
                    event.subjectSeq(),
                    matchedZdt,
                    subscriptionId,
                    SubscriptionState.ACTIVE.name(),
                    matchedZdt);
            if (updated == 0) {
                tx.rollback();
                return false;
            }
            int inserted = database.execute(
                    "INSERT INTO " + PgEventDeliveryStore.TABLE + " (delivery_id, subscription_id, event_id, "
                            + "event_subject_seq, state, attempts, root_correlation_id, causal_depth, available_at, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                            + "ON CONFLICT (subscription_id, event_id) DO NOTHING",
                    delivery.deliveryId(),
                    delivery.subscriptionId(),
                    delivery.eventId(),
                    delivery.eventSubjectSeq(),
                    delivery.state().name(),
                    delivery.attempts(),
                    delivery.rootCorrelationId(),
                    delivery.causalDepth(),
                    EventJsonCodec.toZdt(delivery.availableAt()),
                    EventJsonCodec.toZdt(delivery.createdAt()));
            if (inserted == 0) {
                tx.rollback();
                return false;
            }
            tx.commit();
            return true;
        }
    }

    @Override
    public boolean cancel(String subscriptionId, String ownerUserId, Instant at) {
        var atZdt = EventJsonCodec.toZdt(at);
        try (var tx = database.beginTransaction()) {
            int updated = database.execute(
                    "UPDATE " + TABLE + " SET state = ?, updated_at = ? "
                            + "WHERE subscription_id = ? AND owner_user_id = ? AND state = ?",
                    SubscriptionState.CANCELLED.name(), atZdt, subscriptionId, ownerUserId, SubscriptionState.ACTIVE.name());
            if (updated == 0) {
                updated = database.execute(
                        "UPDATE " + TABLE + " SET state = ?, updated_at = ? "
                                + "WHERE subscription_id = ? AND owner_user_id = ? AND state = ? "
                                + "AND EXISTS (SELECT 1 FROM " + PgEventDeliveryStore.TABLE + " d "
                                + "WHERE d.subscription_id = " + TABLE + ".subscription_id "
                                + "AND (d.state IN (?, ?) OR (d.state = ? AND d.consumed_at IS NULL)))",
                        SubscriptionState.CANCELLED.name(), atZdt, subscriptionId, ownerUserId,
                        SubscriptionState.MATCHED.name(),
                        DeliveryState.PENDING.name(), DeliveryState.SENDING.name(), DeliveryState.DISPATCHED.name());
            }
            if (updated == 0) {
                tx.rollback();
                return false;
            }
            database.execute(
                    "UPDATE " + PgEventDeliveryStore.TABLE + " SET state = ? "
                            + "WHERE subscription_id = ? AND (state = ? OR (state = ? AND consumed_at IS NULL))",
                    DeliveryState.CANCELLED.name(), subscriptionId,
                    DeliveryState.PENDING.name(), DeliveryState.DISPATCHED.name());
            tx.commit();
            return true;
        }
    }

    @Override
    public int expireDue(Instant now, int limit) {
        int effectiveLimit = limit <= 0 ? 100 : Math.min(limit, 1000);
        var nowZdt = EventJsonCodec.toZdt(now);
        return database.execute(
                "UPDATE " + TABLE + " SET state = ?, updated_at = ? WHERE subscription_id IN ("
                        + "SELECT subscription_id FROM " + TABLE + " WHERE state = ? AND expires_at <= ? "
                        + "ORDER BY expires_at ASC LIMIT ?)",
                SubscriptionState.EXPIRED.name(), nowZdt, SubscriptionState.ACTIVE.name(), nowZdt, effectiveLimit);
    }

    @Override
    public List<EventSubscription> list(SubscriberKind subscriberKind, String subscriberId, int limit) {
        int effectiveLimit = limit <= 0 ? 50 : Math.min(limit, 200);
        return database.select(SELECT + " WHERE subscriber_kind = ? AND subscriber_id = ? "
                        + "ORDER BY created_at DESC LIMIT ?",
                PgEventSubscriptionRow.class, subscriberKind.name(), subscriberId, effectiveLimit)
                .stream().map(PgEventSubscriptionStore::toSubscription).toList();
    }

    @Override
    public List<EventSubscription> listActiveByOwner(String ownerUserId, int limit) {
        int effectiveLimit = limit <= 0 ? 200 : Math.min(limit, 500);
        return database.select(SELECT + " WHERE owner_user_id = ? AND state = ? ORDER BY created_at DESC LIMIT ?",
                PgEventSubscriptionRow.class, ownerUserId, SubscriptionState.ACTIVE.name(), effectiveLimit)
                .stream().map(PgEventSubscriptionStore::toSubscription).toList();
    }

    @Override
    public long countActiveByOwner(String ownerUserId) {
        return database.selectOne("SELECT count(*) AS total FROM " + TABLE + " WHERE owner_user_id = ? AND state = ?",
                PgEventCountRow.class, ownerUserId, SubscriptionState.ACTIVE.name())
                .map(row -> row.total != null ? row.total : 0L).orElse(0L);
    }

    @Override
    public long countActiveByTarget(String targetSubjectType, String targetSubjectId) {
        return database.selectOne("SELECT count(*) AS total FROM " + TABLE
                        + " WHERE target_subject_type = ? AND target_subject_id = ? AND state = ?",
                PgEventCountRow.class, targetSubjectType, targetSubjectId, SubscriptionState.ACTIVE.name())
                .map(row -> row.total != null ? row.total : 0L).orElse(0L);
    }

    public int deleteTerminalUpdatedBefore(Instant cutoff, int limit) {
        int effectiveLimit = limit <= 0 ? 1000 : limit;
        return database.execute("DELETE FROM " + TABLE + " WHERE subscription_id IN ("
                        + "SELECT s.subscription_id FROM " + TABLE + " s "
                        + "WHERE s.state IN (?, ?, ?) AND s.updated_at < ? "
                        + "AND NOT EXISTS (SELECT 1 FROM " + PgEventDeliveryStore.TABLE + " d WHERE d.subscription_id = s.subscription_id) "
                        + "ORDER BY s.updated_at ASC LIMIT ?)",
                SubscriptionState.MATCHED.name(), SubscriptionState.CANCELLED.name(), SubscriptionState.EXPIRED.name(),
                EventJsonCodec.toZdt(cutoff), effectiveLimit);
    }

    private Optional<EventSubscription> findByIdempotencyKey(String ownerUserId, String idempotencyKey) {
        return database.selectOne(SELECT + " WHERE owner_user_id = ? AND idempotency_key = ?",
                PgEventSubscriptionRow.class, ownerUserId, idempotencyKey)
                .map(PgEventSubscriptionStore::toSubscription);
    }
}
