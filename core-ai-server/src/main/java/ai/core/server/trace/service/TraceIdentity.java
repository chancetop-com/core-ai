package ai.core.server.trace.service;

import ai.core.server.trace.TraceAttribute;
import ai.core.server.trace.TraceIdentityField;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.TraceUpdate;

import java.time.ZonedDateTime;
import java.util.EnumMap;
import java.util.Map;

/**
 * The identity a trace is attributed by (owner, session, agent) is carried by the root span only.
 * Trace creation and span ingestion run on different queues, so a child span can create the trace
 * document first; the root then fills whatever the first writer left empty.
 *
 * @author stephen
 */
final class TraceIdentity {
    static void backfill(TraceStore traceStore, String traceId, Map<String, String> attrs) {
        var values = new EnumMap<TraceIdentityField, String>(TraceIdentityField.class);
        putIfPresent(values, TraceIdentityField.USER_ID, attrs.get("user.id"));
        putIfPresent(values, TraceIdentityField.SESSION_ID, attrs.get("session.id"));
        putIfPresent(values, TraceIdentityField.AGENT_ID, attrs.get("gen_ai.agent.id"));
        putIfPresent(values, TraceIdentityField.AGENT_NAME, attrs.get("gen_ai.agent.name"));
        putIfPresent(values, TraceIdentityField.PROVIDER_ID, attrs.get(TraceAttribute.GATEWAY_PROVIDER_ID));
        putIfPresent(values, TraceIdentityField.RESOLVED_MODEL, attrs.get(TraceAttribute.GEN_AI_RESOLVED_MODEL));
        if (!values.isEmpty()) traceStore.backfillIdentity(traceId, values);
        backfillRouting(traceStore, traceId, attrs);
    }

    static void backfillProvider(TraceStore traceStore, String traceId, String providerId) {
        if (providerId == null || providerId.isBlank()) return;
        var values = new EnumMap<TraceIdentityField, String>(TraceIdentityField.class);
        values.put(TraceIdentityField.PROVIDER_ID, providerId);
        traceStore.backfillIdentity(traceId, values);
    }

    static void backfillResolvedModel(TraceStore traceStore, String traceId, String resolvedModel) {
        if (resolvedModel == null || resolvedModel.isBlank()) return;
        var values = new EnumMap<TraceIdentityField, String>(TraceIdentityField.class);
        values.put(TraceIdentityField.RESOLVED_MODEL, resolvedModel);
        traceStore.backfillIdentity(traceId, values);
    }

    /**
     * A trace crossed pools as soon as one of its spans did, so this is written unconditionally when a
     * span reports it — unlike the text identity columns, which only fill what is still empty.
     */
    static void backfillCrossPool(TraceStore traceStore, String traceId, Map<String, String> attrs) {
        if (!Boolean.TRUE.equals(TraceRoutingFields.crossPoolFallback(attrs))) return;
        var update = new TraceUpdate();
        update.traceId = traceId;
        update.crossPoolFallback = Boolean.TRUE;
        update.updatedAt = ZonedDateTime.now();
        traceStore.update(update);
    }

    /** Gateway routing columns only, for ingest paths that already backfilled the other identity fields. */
    static void backfillRouting(TraceStore traceStore, String traceId, Map<String, String> attrs) {
        if (attrs == null) return;
        var values = new EnumMap<TraceIdentityField, String>(TraceIdentityField.class);
        putIfPresent(values, TraceIdentityField.TRAFFIC_PLANE, attrs.get(TraceAttribute.GATEWAY_TRAFFIC_PLANE));
        putIfPresent(values, TraceIdentityField.ROUTING_POOL, attrs.get(TraceAttribute.GATEWAY_ROUTING_POOL));
        putIfPresent(values, TraceIdentityField.REQUESTED_POOL, attrs.get(TraceAttribute.GATEWAY_REQUESTED_POOL));
        putIfPresent(values, TraceIdentityField.FALLBACK_REASON, attrs.get(TraceAttribute.GATEWAY_FALLBACK_REASON));
        if (!values.isEmpty()) traceStore.backfillIdentity(traceId, values);
        backfillCrossPool(traceStore, traceId, attrs);
    }

    /** Provider, resolved model and routing columns of a persisted gateway span. */
    static void backfillSpanGateway(TraceStore traceStore, String traceId, String providerId, String resolvedModel,
                                    Map<String, String> attrs) {
        backfillProvider(traceStore, traceId, providerId);
        backfillResolvedModel(traceStore, traceId, resolvedModel);
        backfillRouting(traceStore, traceId, attrs);
    }

    private static void putIfPresent(Map<TraceIdentityField, String> target, TraceIdentityField field, String value) {
        if (value != null && !value.isBlank()) target.put(field, value);
    }

    private TraceIdentity() {
    }
}
