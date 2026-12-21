package ai.core.server.event;

import ai.core.event.EventTypes;
import ai.core.event.SubscriberKind;
import ai.core.event.SubscriptionMode;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TriggerType;
import ai.core.server.run.AgentRunStore;
import ai.core.server.run.AgentRunner;
import ai.core.server.run.RunTimeouts;
import ai.core.server.util.IdLists;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Launches a detached {@link AgentRun} for a referenced subagent using subscribe-then-launch ordering
 * so the caller session is reliably woken by {@code agent.run.ended}.
 *
 * @author stephen
 */
public class DetachedAgentInvocationService {
    private static final Logger LOGGER = LoggerFactory.getLogger(DetachedAgentInvocationService.class);
    private static final long TTL_MARGIN_SECONDS = 3600L;

    public static String defaultFollowupInstruction(String targetAgentName, String runId) {
        var name = targetAgentName != null && !targetAgentName.isBlank() ? targetAgentName : "subagent";
        return "A job you dispatched to " + name + " ended. Full result: run " + runId
                + "; preview below. Read the result and continue your task.";
    }

    public static long deriveTtlSeconds(AgentDefinition targetDefinition, Long overrideTtlSeconds,
                                        EventSubscriptionConfig config) {
        long maxRetention = config.maxAllowedTtlByRetentionSeconds();
        long maxAllowed = Math.min(EventSubscriptionConfig.MAX_TTL_SECONDS, maxRetention);
        if (overrideTtlSeconds != null) {
            return Math.max(EventSubscriptionConfig.MIN_TTL_SECONDS, Math.min(overrideTtlSeconds, maxAllowed));
        }
        long timeout = RunTimeouts.seconds(targetDefinition);
        long desired = timeout + TTL_MARGIN_SECONDS;
        return Math.max(EventSubscriptionConfig.MIN_TTL_SECONDS, Math.min(desired, maxAllowed));
    }

    private final AgentDefinitionStore agentDefinitionStore;
    private final AgentRunStore agentRunStore;
    private final AgentRunner agentRunner;
    private final EventSubscriptionService subscriptionService;
    private final EventSubscriptionConfig config;

    public DetachedAgentInvocationService(AgentDefinitionStore agentDefinitionStore,
                                          AgentRunStore agentRunStore,
                                          AgentRunner agentRunner,
                                          EventSubscriptionService subscriptionService,
                                          EventSubscriptionConfig config) {
        this.agentDefinitionStore = agentDefinitionStore;
        this.agentRunStore = agentRunStore;
        this.agentRunner = agentRunner;
        this.subscriptionService = subscriptionService;
        this.config = config;
    }

    public LaunchResult launch(LaunchRequest request) {
        validateRequest(request);
        requireParentReference(request.parentDefinition(), request.subAgentId());
        var target = agentDefinitionStore.get(request.subAgentId())
                .orElseThrow(() -> new NotFoundException("subagent not found, id=" + request.subAgentId()));
        if (!AgentDependencyAccessPolicy.hasUsablePublishedSubAgent(target)) {
            throw new BadRequestException("subagent is unavailable, id=" + request.subAgentId(), "SUBAGENT_UNAVAILABLE");
        }

        var now = ZonedDateTime.now();
        var runEntity = buildPendingRun(target, request, now);
        agentRunStore.insert(runEntity);

        SubscribeResponse subResponse;
        try {
            subResponse = createSubscription(runEntity.id, target, request);
        } catch (RuntimeException | Error e) {
            agentRunStore.deleteIfPending(runEntity.id);
            throw e;
        }

        agentRunner.submitPreparedRun(runEntity, target);
        LOGGER.info("launched detached subagent run, runId={}, subAgentId={}, subscriptionId={}, sessionId={}",
                runEntity.id, target.id, subResponse.subscriptionId(), request.subscriberSessionId());
        return new LaunchResult(runEntity.id, subResponse.subscriptionId(), subResponse.matchedImmediately());
    }

    private void validateRequest(LaunchRequest request) {
        if (request == null || request.subAgentId() == null || request.subAgentId().isBlank()) {
            throw new BadRequestException("subAgentId is required", "INVALID_REQUEST");
        }
        if (request.ownerUserId() == null || request.ownerUserId().isBlank()) {
            throw new BadRequestException("ownerUserId is required", "INVALID_REQUEST");
        }
        if (request.subscriberSessionId() == null || request.subscriberSessionId().isBlank()) {
            throw new BadRequestException("subscriberSessionId is required", "INVALID_REQUEST");
        }
        if (request.query() == null || request.query().isBlank()) {
            throw new BadRequestException("query is required", "INVALID_REQUEST");
        }
    }

    private void requireParentReference(AgentDefinition parent, String subAgentId) {
        if (parent == null) return;
        var mounted = parent.publishedConfig != null ? parent.publishedConfig.subAgentIds : parent.subAgentIds;
        if (!IdLists.clean(mounted).contains(subAgentId)) {
            throw new BadRequestException("subagent is not mounted on parent definition, id=" + subAgentId,
                    "SUBAGENT_NOT_MOUNTED");
        }
    }

    private AgentRun buildPendingRun(AgentDefinition target, LaunchRequest request, ZonedDateTime now) {
        var run = new AgentRun();
        run.id = UUID.randomUUID().toString();
        run.agentId = target.id;
        run.userId = request.ownerUserId();
        run.triggeredBy = TriggerType.SUBAGENT;
        run.status = RunStatus.PENDING;
        run.input = request.query();
        run.parentRunId = request.createdByRunId();
        run.parentSessionId = request.subscriberSessionId();
        run.startedAt = now;
        run.queuedAt = now;
        return run;
    }

    private SubscribeResponse createSubscription(String runId, AgentDefinition target, LaunchRequest request) {
        var instruction = request.instruction() != null && !request.instruction().isBlank()
                ? request.instruction()
                : defaultFollowupInstruction(target.name, runId);
        var filter = request.outcomes() == null || request.outcomes().isEmpty()
                ? Map.<String, List<String>>of()
                : Map.of("outcome", request.outcomes());
        long ttl = deriveTtlSeconds(target, request.ttlSeconds(), config);
        var subRequest = new SubscribeRequest(
                EventTypes.SUBJECT_AGENT_RUN,
                runId,
                List.of(EventTypes.AGENT_RUN_ENDED),
                filter,
                SubscriptionMode.ONCE,
                instruction,
                request.originalTask(),
                false,
                false,
                ttl,
                request.idempotencyKey());
        var identity = new SubscribeResponse.SubscriberIdentity(
                SubscriberKind.SESSION,
                request.subscriberSessionId(),
                request.ownerUserId(),
                request.createdByRunId(),
                0,
                null);
        return subscriptionService.subscribeInternal(subRequest, identity, true);
    }

    public record LaunchRequest(
            AgentDefinition parentDefinition,
            String subAgentId,
            String query,
            String ownerUserId,
            String subscriberSessionId,
            String createdByRunId,
            List<String> outcomes,
            String instruction,
            String originalTask,
            Long ttlSeconds,
            String idempotencyKey) {

        public static LaunchRequest ofSession(AgentDefinition parentDefinition, String subAgentId, String query,
                                              String ownerUserId, String subscriberSessionId) {
            return new LaunchRequest(parentDefinition, subAgentId, query, ownerUserId, subscriberSessionId,
                    null, null, null, null, null, null);
        }
    }

    public record LaunchResult(String runId, String subscriptionId, boolean matchedImmediately) {
    }
}
