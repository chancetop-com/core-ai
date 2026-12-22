package ai.core.server.event;

import ai.core.event.EventCatalog;
import ai.core.event.EventDeliveryStore;
import ai.core.event.EventFilter;
import ai.core.event.EventStore;
import ai.core.event.EventSubscription;
import ai.core.event.EventSubscriptionCoordinator;
import ai.core.event.EventSubscriptionStore;
import ai.core.event.SubscriberKind;
import ai.core.event.SubscriptionMode;
import ai.core.event.SubscriptionState;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Application service for creating, validating, cancelling, and querying event subscriptions.
 *
 * @author stephen
 */
public class EventSubscriptionService {
    private static final Logger LOGGER = LoggerFactory.getLogger(EventSubscriptionService.class);
    private static final int MAX_EVENT_TYPES = 16;
    private static final int MAX_INSTRUCTION_LENGTH = 4000;
    private static final int MAX_ORIGINAL_TASK_LENGTH = 1000;
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;
    private static final int MAX_CYCLE_DEPTH = 8;
    private static final String TRIGGER_KIND_AGENT_RUN = "AGENT_RUN";

    private static List<String> normalizeEventTypes(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new BadRequestException("eventTypes must not be empty", "UNSUPPORTED_EVENT_TYPE");
        }
        var deduped = new LinkedHashSet<String>();
        for (var item : raw) {
            if (item == null || item.isBlank()) {
                throw new BadRequestException("eventTypes must not contain blank entries", "UNSUPPORTED_EVENT_TYPE");
            }
            deduped.add(item.trim());
        }
        if (deduped.size() > MAX_EVENT_TYPES) {
            throw new BadRequestException("eventTypes exceeds max " + MAX_EVENT_TYPES, "UNSUPPORTED_EVENT_TYPE");
        }
        return List.copyOf(deduped);
    }

    private static Map<String, List<String>> normalizeFilter(Map<String, List<String>> raw) {
        if (raw == null || raw.isEmpty()) return Map.of();
        var cleaned = new LinkedHashMap<String, List<String>>();
        for (var entry : raw.entrySet()) {
            var values = entry.getValue();
            if (values == null || values.isEmpty()) continue;
            var cleanedValues = new ArrayList<String>(values.size());
            for (var v : values) {
                if (v != null && !v.isBlank()) cleanedValues.add(v.trim());
            }
            if (!cleanedValues.isEmpty()) {
                var key = entry.getKey() == null ? null : entry.getKey().trim();
                cleaned.put(key, List.copyOf(cleanedValues));
            }
        }
        return cleaned;
    }

    private static String normalizeInstruction(String instruction) {
        if (instruction == null || instruction.isBlank()) {
            throw new BadRequestException("instruction is required", "INVALID_INSTRUCTION");
        }
        var trimmed = instruction.trim();
        if (trimmed.length() > MAX_INSTRUCTION_LENGTH) {
            throw new BadRequestException("instruction exceeds max length " + MAX_INSTRUCTION_LENGTH, "INVALID_INSTRUCTION");
        }
        return trimmed;
    }

    private static String normalizeOptionalText(String value, int maxLength, String errorCode) {
        if (value == null || value.isBlank()) return null;
        var trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new BadRequestException("value exceeds max length " + maxLength, errorCode);
        }
        return trimmed;
    }

    private static String nodeKey(String kind, String id) {
        return kind + ":" + id;
    }

    private final EventStore eventStore;
    private final EventSubscriptionStore subscriptionStore;
    private final EventDeliveryStore deliveryStore;
    private final EventCatalog catalog;
    private final SubjectTypeRegistry subjectTypeRegistry;
    private final EventSubscriptionConfig config;
    private volatile EventSubscriptionCoordinator coordinator;

    public EventSubscriptionService(EventStore eventStore,
                                    EventSubscriptionStore subscriptionStore,
                                    EventDeliveryStore deliveryStore,
                                    EventCatalog catalog,
                                    SubjectTypeRegistry subjectTypeRegistry,
                                    EventSubscriptionConfig config) {
        this.eventStore = eventStore;
        this.subscriptionStore = subscriptionStore;
        this.deliveryStore = deliveryStore;
        this.catalog = catalog;
        this.subjectTypeRegistry = subjectTypeRegistry;
        this.config = config;
    }

    public void setCoordinator(EventSubscriptionCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    public SubscribeResponse subscribe(SubscribeRequest request, SubscribeResponse.SubscriberIdentity identity) {
        return subscribeInternal(request, identity, false);
    }

    public SubscribeResponse subscribeInternal(SubscribeRequest request, SubscribeResponse.SubscriberIdentity identity,
                                               boolean skipReadabilityCheck) {
        if (!config.subscriptionEnabled) {
            throw new BadRequestException("event subscriptions are currently disabled", "EVENT_SUBSCRIPTIONS_DISABLED");
        }
        validateIdentity(identity);
        var descriptor = resolveSubjectDescriptor(request);
        if (!skipReadabilityCheck) {
            descriptor.accessPolicy().requireReadable(identity.ownerUserId(), request.targetSubjectId());
        }
        checkSelfSubscription(request, identity);
        var sub = buildValidatedSubscription(request, identity, descriptor);
        return persistAndMatch(sub, descriptor, request.targetSubjectId());
    }

    private EventSubscription buildValidatedSubscription(SubscribeRequest request,
                                                         SubscribeResponse.SubscriberIdentity identity,
                                                         SubjectTypeDescriptor descriptor) {
        var eventTypes = normalizeEventTypes(request.eventTypes());
        var filter = normalizeFilter(request.filter());
        validateFilter(descriptor.subjectType(), eventTypes, filter);
        var mode = request.mode() != null ? request.mode() : SubscriptionMode.ONCE;
        if (mode != SubscriptionMode.ONCE) {
            throw new BadRequestException("only ONCE subscription mode is supported in P0", "MODE_NOT_SUPPORTED");
        }
        var instruction = normalizeInstruction(request.instruction());
        var originalTask = normalizeOptionalText(request.originalTask(), MAX_ORIGINAL_TASK_LENGTH, "INVALID_ORIGINAL_TASK");
        var idempotencyKey = normalizeOptionalText(request.idempotencyKey(), MAX_IDEMPOTENCY_KEY_LENGTH, "INVALID_IDEMPOTENCY_KEY");
        long ttlSeconds = validateTtl(request.expiresInSeconds());
        long afterSeq = resolveAfterSeq(request);
        var lineage = resolveAndValidateLineage(identity);
        checkCycle(identity, descriptor, request.targetSubjectId());
        checkQuotas(identity.ownerUserId(), descriptor.subjectType(), request.targetSubjectId());
        var now = Instant.now();
        return new EventSubscription(
                "sub_" + UUID.randomUUID(), identity.kind(), identity.subscriberId(), identity.ownerUserId(),
                descriptor.subjectType(), request.targetSubjectId(), eventTypes, filter, mode, instruction,
                originalTask, request.notifyOnExpiry(), SubscriptionState.ACTIVE, lineage.depth(),
                lineage.correlationId(), afterSeq, 0L, idempotencyKey, identity.createdByRunId(),
                null, null, now, now.plusSeconds(ttlSeconds), now);
    }

    private SubscribeResponse persistAndMatch(EventSubscription sub, SubjectTypeDescriptor descriptor, String targetSubjectId) {
        var saved = subscriptionStore.insertIfAbsent(sub);
        boolean matchedImmediately = false;
        var currentCoordinator = coordinator;
        if (currentCoordinator != null && saved.state() == SubscriptionState.ACTIVE) {
            matchedImmediately = currentCoordinator.matchSingleSubscription(saved.subscriptionId(), Instant.now());
            if (matchedImmediately) {
                saved = subscriptionStore.get(saved.subscriptionId()).orElse(saved);
            }
        }
        var targetState = descriptor.stateLookup() != null ? descriptor.stateLookup().apply(targetSubjectId) : null;
        LOGGER.info("created event subscription, subscriptionId={}, subscriberKind={}, subscriberId={}, target={}:{}, matchedImmediately={}",
                saved.subscriptionId(), saved.subscriberKind(), saved.subscriberId(),
                saved.targetSubjectType(), saved.targetSubjectId(), matchedImmediately);
        return new SubscribeResponse(saved.subscriptionId(), saved.state(), saved.expiresAt(),
                saved.targetSubjectType(), saved.targetSubjectId(), saved.eventTypes(),
                saved.mode(), matchedImmediately, targetState);
    }

    public void cancel(String subscriptionId, String ownerUserId) {
        var existing = subscriptionStore.get(subscriptionId)
                .filter(s -> s.ownerUserId().equals(ownerUserId))
                .orElseThrow(() -> new NotFoundException("subscription not found, id=" + subscriptionId));
        if (!subscriptionStore.cancel(existing.subscriptionId(), ownerUserId, Instant.now())) {
            throw new BadRequestException("subscription is already terminal, id=" + subscriptionId, "ALREADY_TERMINAL");
        }
        LOGGER.info("cancelled event subscription, subscriptionId={}, ownerUserId={}", subscriptionId, ownerUserId);
    }

    public EventSubscription get(String subscriptionId, String ownerUserId) {
        return subscriptionStore.get(subscriptionId)
                .filter(s -> s.ownerUserId().equals(ownerUserId))
                .orElseThrow(() -> new NotFoundException("subscription not found, id=" + subscriptionId));
    }

    public List<EventSubscription> list(SubscriberKind subscriberKind, String subscriberId, String ownerUserId, int limit) {
        return subscriptionStore.list(subscriberKind, subscriberId, limit).stream()
                .filter(s -> s.ownerUserId().equals(ownerUserId))
                .toList();
    }

    private void validateIdentity(SubscribeResponse.SubscriberIdentity identity) {
        if (identity == null || identity.kind() == null
                || identity.subscriberId() == null || identity.subscriberId().isBlank()
                || identity.ownerUserId() == null || identity.ownerUserId().isBlank()) {
            throw new BadRequestException("subscriber identity is required", "INVALID_SUBSCRIBER");
        }
        if (identity.kind() == SubscriberKind.SESSION && identity.subscriberId().startsWith("subagent:")) {
            throw new BadRequestException("subagent sessions cannot create subscriptions directly", "SUBAGENT_NOT_SUPPORTED");
        }
    }

    private SubjectTypeDescriptor resolveSubjectDescriptor(SubscribeRequest request) {
        if (request == null || request.targetSubjectType() == null || request.targetSubjectType().isBlank()
                || request.targetSubjectId() == null || request.targetSubjectId().isBlank()) {
            throw new NotFoundException("target subject not found", "TARGET_NOT_FOUND");
        }
        var descriptor = subjectTypeRegistry.get(request.targetSubjectType())
                .orElseThrow(() -> new BadRequestException("unsupported subject type: " + request.targetSubjectType(), "UNSUPPORTED_SUBJECT_TYPE"));
        if (!descriptor.exists().test(request.targetSubjectId())) {
            throw new NotFoundException("target subject not found, id=" + request.targetSubjectId(), "TARGET_NOT_FOUND");
        }
        return descriptor;
    }

    private void checkSelfSubscription(SubscribeRequest request, SubscribeResponse.SubscriberIdentity identity) {
        if (identity.kind() == SubscriberKind.AGENT
                && identity.createdByRunId() != null
                && identity.createdByRunId().equals(request.targetSubjectId())) {
            throw new BadRequestException("agent run cannot subscribe to itself", "SELF_SUBSCRIPTION_NOT_ALLOWED");
        }
        if (identity.kind() == SubscriberKind.SESSION && identity.subscriberId().equals(request.targetSubjectId())) {
            throw new BadRequestException("session cannot subscribe to itself", "SELF_SUBSCRIPTION_NOT_ALLOWED");
        }
    }

    private void validateFilter(String subjectType, List<String> eventTypes, Map<String, List<String>> filter) {
        var eventFilter = new EventFilter(eventTypes, filter);
        try {
            eventFilter.validate(catalog, subjectType);
        } catch (IllegalArgumentException e) {
            var msg = e.getMessage() != null ? e.getMessage() : "invalid filter";
            String code = msg.contains("filter field") ? "UNSUPPORTED_FILTER_FIELD"
                    : msg.contains("outcome") ? "INVALID_FILTER_VALUE" : "UNSUPPORTED_EVENT_TYPE";
            throw new BadRequestException(msg, code, e);
        }
    }

    private long validateTtl(Long requestedTtl) {
        long ttl = requestedTtl != null ? requestedTtl : EventSubscriptionConfig.DEFAULT_TTL_SECONDS;
        if (ttl < EventSubscriptionConfig.MIN_TTL_SECONDS || ttl > EventSubscriptionConfig.MAX_TTL_SECONDS) {
            throw new BadRequestException("expiresInSeconds must be between "
                    + EventSubscriptionConfig.MIN_TTL_SECONDS + " and " + EventSubscriptionConfig.MAX_TTL_SECONDS,
                    "INVALID_TTL");
        }
        long maxByRetention = config.maxAllowedTtlByRetentionSeconds();
        if (ttl > maxByRetention) {
            throw new BadRequestException("subscription TTL exceeds event retention window", "TTL_EXCEEDS_EVENT_RETENTION");
        }
        return ttl;
    }

    private long resolveAfterSeq(SubscribeRequest request) {
        if (!request.fromNow()) return 0L;
        if (eventStore instanceof PgEventStore pgStore) {
            return pgStore.lastSeqLocked(request.targetSubjectType(), request.targetSubjectId());
        }
        return eventStore.lastSeq(request.targetSubjectType(), request.targetSubjectId());
    }

    private Lineage resolveAndValidateLineage(SubscribeResponse.SubscriberIdentity identity) {
        int depth = identity.parentCausalDepth();
        String correlationId = identity.parentCorrelationId();
        if (depth == 0 && identity.createdByRunId() != null && !identity.createdByRunId().isBlank()) {
            var parentDelivery = deliveryStore.findByTriggerRef(TRIGGER_KIND_AGENT_RUN, identity.createdByRunId()).orElse(null);
            if (parentDelivery != null) {
                depth = parentDelivery.causalDepth() + 1;
                correlationId = correlationId != null ? correlationId : parentDelivery.rootCorrelationId();
            }
        }
        if (depth >= config.effectiveMaxCausalDepth()) {
            throw new BadRequestException("causation depth exceeded limit " + config.effectiveMaxCausalDepth(),
                    "CAUSATION_DEPTH_EXCEEDED");
        }
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = "corr-" + UUID.randomUUID();
        } else if (config.maxTriggersPerCorrelation > 0
                && deliveryStore.countDispatchedByCorrelation(correlationId) >= config.maxTriggersPerCorrelation) {
            throw new BadRequestException("correlation trigger budget exceeded", "CORRELATION_BUDGET_EXCEEDED");
        }
        return new Lineage(depth, correlationId);
    }

    private void checkCycle(SubscribeResponse.SubscriberIdentity identity, SubjectTypeDescriptor descriptor, String targetSubjectId) {
        var active = subscriptionStore.listActiveByOwner(identity.ownerUserId(), 200);
        if (active.isEmpty()) return;
        var graph = buildActiveGraph(active);
        var subscriberNode = nodeKey(identity.kind().name(), identity.subscriberId());
        var targetNodes = new LinkedHashSet<String>();
        targetNodes.add(nodeKey(descriptor.subjectType(), targetSubjectId));
        var scope = descriptor.scopeOf() != null ? descriptor.scopeOf().apply(targetSubjectId) : null;
        if (scope != null && scope.subjectKey() != null && !scope.subjectKey().isBlank()) {
            targetNodes.add(nodeKey(SubscriberKind.AGENT.name(), scope.subjectKey()));
        }
        for (var targetNode : targetNodes) {
            if (targetNode.equals(subscriberNode) || canReach(graph, subscriberNode, targetNode)) {
                throw new BadRequestException("active subscription cycle detected", "SUBSCRIPTION_CYCLE_DETECTED");
            }
        }
    }

    private Map<String, Set<String>> buildActiveGraph(List<EventSubscription> active) {
        var graph = new HashMap<String, Set<String>>();
        for (var sub : active) {
            var to = nodeKey(sub.subscriberKind().name(), sub.subscriberId());
            var fromSubject = nodeKey(sub.targetSubjectType(), sub.targetSubjectId());
            graph.computeIfAbsent(fromSubject, k -> new HashSet<>()).add(to);
            addAgentScopeEdge(graph, sub, to);
        }
        return graph;
    }

    private void addAgentScopeEdge(Map<String, Set<String>> graph, EventSubscription sub, String to) {
        var desc = subjectTypeRegistry.get(sub.targetSubjectType()).orElse(null);
        if (desc == null || desc.scopeOf() == null) return;
        var scope = desc.scopeOf().apply(sub.targetSubjectId());
        if (scope != null && scope.subjectKey() != null && !scope.subjectKey().isBlank()) {
            graph.computeIfAbsent(nodeKey(SubscriberKind.AGENT.name(), scope.subjectKey()), k -> new HashSet<>()).add(to);
        }
    }

    private boolean canReach(Map<String, Set<String>> graph, String start, String goal) {
        var visited = new HashSet<String>();
        var queue = new ArrayDeque<NodeDepth>();
        queue.add(new NodeDepth(start, 0));
        visited.add(start);
        while (!queue.isEmpty()) {
            var current = queue.poll();
            if (current.depth() >= MAX_CYCLE_DEPTH) continue;
            var neighbors = graph.get(current.node());
            if (neighbors == null) continue;
            for (var next : neighbors) {
                if (next.equals(goal)) return true;
                if (visited.add(next)) queue.add(new NodeDepth(next, current.depth() + 1));
            }
        }
        return false;
    }

    private void checkQuotas(String ownerUserId, String subjectType, String subjectId) {
        if (config.maxActivePerOwner > 0 && subscriptionStore.countActiveByOwner(ownerUserId) >= config.maxActivePerOwner) {
            throw new BadRequestException("active subscription quota exceeded for owner", "SUBSCRIPTION_QUOTA_EXCEEDED");
        }
        if (config.maxActivePerTarget > 0 && subscriptionStore.countActiveByTarget(subjectType, subjectId) >= config.maxActivePerTarget) {
            throw new BadRequestException("active subscription quota exceeded for target", "SUBSCRIPTION_QUOTA_EXCEEDED");
        }
    }

    private record Lineage(int depth, String correlationId) {
    }

    private record NodeDepth(String node, int depth) {
    }
}
