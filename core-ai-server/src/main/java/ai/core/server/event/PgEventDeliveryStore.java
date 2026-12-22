package ai.core.server.event;

import ai.core.event.DeliveryState;
import ai.core.event.EventDelivery;
import ai.core.event.EventDeliveryStore;
import ai.core.event.SubscriptionState;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL implementation of {@link EventDeliveryStore} backed by {@code app.event_deliveries}.
 *
 * @author stephen
 */
public class PgEventDeliveryStore implements EventDeliveryStore {
    static final String TABLE = "app.event_deliveries";
    private static final String COLUMNS = "delivery_id, subscription_id, event_id, event_subject_seq, state, "
            + "attempts, root_correlation_id, causal_depth, available_at, lease_until, owner_instance, "
            + "trigger_kind, trigger_ref, consumed_at, enqueued_at, last_error, created_at, dispatched_at";
    private static final String SELECT = "SELECT " + COLUMNS + " FROM " + TABLE;

    static EventDelivery toDelivery(PgEventDeliveryRow row) {
        return new EventDelivery(
                row.deliveryId,
                row.subscriptionId,
                row.eventId,
                row.eventSubjectSeq != null ? row.eventSubjectSeq : 0L,
                DeliveryState.valueOf(row.state),
                row.attempts != null ? row.attempts : 0,
                row.rootCorrelationId,
                row.causalDepth != null ? row.causalDepth : 0,
                EventJsonCodec.toInstant(row.availableAt),
                EventJsonCodec.toInstant(row.leaseUntil),
                row.ownerInstance,
                row.triggerKind,
                row.triggerRef,
                EventJsonCodec.toInstant(row.consumedAt),
                EventJsonCodec.toInstant(row.enqueuedAt),
                row.lastError,
                EventJsonCodec.toInstant(row.createdAt),
                EventJsonCodec.toInstant(row.dispatchedAt));
    }

    @Inject
    public Database database;

    @Override
    public boolean insertIfAbsent(EventDelivery delivery) {
        return database.execute(
                "INSERT INTO " + TABLE + " (delivery_id, subscription_id, event_id, event_subject_seq, state, "
                        + "attempts, root_correlation_id, causal_depth, available_at, created_at) "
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
                EventJsonCodec.toZdt(delivery.createdAt())) > 0;
    }

    @Override
    public Optional<EventDelivery> get(String deliveryId) {
        return database.selectOne(SELECT + " WHERE delivery_id = ?", PgEventDeliveryRow.class, deliveryId)
                .map(PgEventDeliveryStore::toDelivery);
    }

    @Override
    public Optional<EventDelivery> claimNextDue(String instanceId, Instant leaseUntil, Instant now) {
        var nowZdt = EventJsonCodec.toZdt(now);
        var leaseZdt = EventJsonCodec.toZdt(leaseUntil);
        try (var tx = database.beginTransaction()) {
            var rowOpt = database.selectOne(
                    SELECT + " WHERE (state = ? AND available_at <= ?) OR (state = ? AND lease_until <= ?) "
                            + "ORDER BY created_at ASC, delivery_id ASC LIMIT 1 FOR UPDATE SKIP LOCKED",
                    PgEventDeliveryRow.class,
                    DeliveryState.PENDING.name(), nowZdt,
                    DeliveryState.SENDING.name(), nowZdt);
            if (rowOpt.isEmpty()) {
                tx.commit();
                return Optional.empty();
            }
            var row = rowOpt.get();
            int nextAttempts = (row.attempts != null ? row.attempts : 0) + 1;
            database.execute(
                    "UPDATE " + TABLE + " SET state = ?, owner_instance = ?, lease_until = ?, attempts = ? "
                            + "WHERE delivery_id = ?",
                    DeliveryState.SENDING.name(), instanceId, leaseZdt, nextAttempts, row.deliveryId);
            tx.commit();
            row.state = DeliveryState.SENDING.name();
            row.ownerInstance = instanceId;
            row.leaseUntil = leaseZdt;
            row.attempts = nextAttempts;
            return Optional.of(toDelivery(row));
        }
    }

    @Override
    public void markDispatched(String deliveryId, String triggerKind, String triggerRef, Instant at) {
        database.execute(
                "UPDATE " + TABLE + " SET state = ?, trigger_kind = ?, trigger_ref = ?, "
                        + "lease_until = NULL, owner_instance = NULL, last_error = NULL, dispatched_at = ? "
                        + "WHERE delivery_id = ?",
                DeliveryState.DISPATCHED.name(), triggerKind, triggerRef, EventJsonCodec.toZdt(at), deliveryId);
    }

    @Override
    public void markRetry(String deliveryId, Instant availableAt, String error) {
        database.execute(
                "UPDATE " + TABLE + " SET state = ?, available_at = ?, lease_until = NULL, "
                        + "owner_instance = NULL, last_error = ? WHERE delivery_id = ?",
                DeliveryState.PENDING.name(), EventJsonCodec.toZdt(availableAt), truncateError(error), deliveryId);
    }

    @Override
    public void markFailed(String deliveryId, String error) {
        database.execute(
                "UPDATE " + TABLE + " SET state = ?, lease_until = NULL, owner_instance = NULL, last_error = ? "
                        + "WHERE delivery_id = ?",
                DeliveryState.FAILED.name(), truncateError(error), deliveryId);
    }

    @Override
    public void markDeadLetter(String deliveryId, String error) {
        database.execute(
                "UPDATE " + TABLE + " SET state = ?, lease_until = NULL, owner_instance = NULL, last_error = ? "
                        + "WHERE delivery_id = ?",
                DeliveryState.DEAD_LETTER.name(), truncateError(error), deliveryId);
    }

    @Override
    public boolean consumeByHandler(String deliveryId, Instant at) {
        return database.execute(
                "UPDATE " + TABLE + " SET consumed_at = ? "
                        + "WHERE delivery_id = ? AND consumed_at IS NULL AND state = ? "
                        + "AND EXISTS (SELECT 1 FROM " + PgEventSubscriptionStore.TABLE + " s "
                        + "WHERE s.subscription_id = " + TABLE + ".subscription_id AND s.state <> ?)",
                EventJsonCodec.toZdt(at), deliveryId, DeliveryState.DISPATCHED.name(),
                SubscriptionState.CANCELLED.name()) > 0;
    }

    @Override
    public void markEnqueued(String deliveryId, Instant at) {
        database.execute("UPDATE " + TABLE + " SET enqueued_at = ? WHERE delivery_id = ?",
                EventJsonCodec.toZdt(at), deliveryId);
    }

    @Override
    public void releaseConsumption(String deliveryId) {
        database.execute("UPDATE " + TABLE + " SET consumed_at = NULL, enqueued_at = NULL WHERE delivery_id = ?",
                deliveryId);
    }

    @Override
    public List<EventDelivery> resetStaleConsumptions(Instant consumedBefore, int limit) {
        int effectiveLimit = limit <= 0 ? 50 : Math.min(limit, 200);
        var reset = new ArrayList<EventDelivery>();
        try (var tx = database.beginTransaction()) {
            var stale = database.select(
                    SELECT + " WHERE state = ? AND consumed_at < ? AND enqueued_at IS NULL "
                            + "ORDER BY consumed_at ASC LIMIT ? FOR UPDATE SKIP LOCKED",
                    PgEventDeliveryRow.class,
                    DeliveryState.DISPATCHED.name(), EventJsonCodec.toZdt(consumedBefore), effectiveLimit);
            for (var row : stale) {
                database.execute("UPDATE " + TABLE + " SET consumed_at = NULL WHERE delivery_id = ?", row.deliveryId);
                row.consumedAt = null;
                reset.add(toDelivery(row));
            }
            tx.commit();
        }
        return reset;
    }

    @Override
    public long countDispatchedByCorrelation(String rootCorrelationId) {
        return database.selectOne("SELECT count(*) AS total FROM " + TABLE
                        + " WHERE root_correlation_id = ? AND state = ?",
                PgEventCountRow.class, rootCorrelationId, DeliveryState.DISPATCHED.name())
                .map(row -> row.total != null ? row.total : 0L).orElse(0L);
    }

    @Override
    public Optional<EventDelivery> findByTriggerRef(String triggerKind, String triggerRef) {
        return database.selectOne(SELECT + " WHERE trigger_kind = ? AND trigger_ref = ? ORDER BY created_at DESC LIMIT 1",
                PgEventDeliveryRow.class, triggerKind, triggerRef)
                .map(PgEventDeliveryStore::toDelivery);
    }

    @Override
    public List<EventDelivery> listBySubscription(String subscriptionId, int limit) {
        int effectiveLimit = limit <= 0 ? 50 : Math.min(limit, 200);
        return database.select(SELECT + " WHERE subscription_id = ? ORDER BY event_subject_seq ASC LIMIT ?",
                PgEventDeliveryRow.class, subscriptionId, effectiveLimit)
                .stream().map(PgEventDeliveryStore::toDelivery).toList();
    }

    public int deleteTerminalBefore(Instant normalCutoff, Instant deadLetterCutoff, int limit) {
        int effectiveLimit = limit <= 0 ? 1000 : limit;
        int deletedNormal = database.execute("DELETE FROM " + TABLE + " WHERE delivery_id IN ("
                        + "SELECT delivery_id FROM " + TABLE
                        + " WHERE state IN (?, ?, ?) AND created_at < ? ORDER BY created_at ASC LIMIT ?)",
                DeliveryState.DISPATCHED.name(), DeliveryState.FAILED.name(), DeliveryState.CANCELLED.name(),
                EventJsonCodec.toZdt(normalCutoff), effectiveLimit);
        int deletedDeadLetter = database.execute("DELETE FROM " + TABLE + " WHERE delivery_id IN ("
                        + "SELECT delivery_id FROM " + TABLE
                        + " WHERE state = ? AND created_at < ? ORDER BY created_at ASC LIMIT ?)",
                DeliveryState.DEAD_LETTER.name(), EventJsonCodec.toZdt(deadLetterCutoff), effectiveLimit);
        return deletedNormal + deletedDeadLetter;
    }

    private String truncateError(String error) {
        if (error == null) return null;
        return error.length() > 500 ? error.substring(0, 500) : error;
    }
}
