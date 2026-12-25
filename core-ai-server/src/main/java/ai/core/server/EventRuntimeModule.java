package ai.core.server;

import ai.core.event.EventCatalog;
import ai.core.event.EventDeliveryStore;
import ai.core.event.EventStore;
import ai.core.event.EventSubscriptionCoordinator;
import ai.core.event.EventSubscriptionStore;
import ai.core.event.EventTriggerSinkRegistry;
import ai.core.event.EventTypes;
import ai.core.event.SubscriberKind;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.SubAgentAssembler;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.event.AgentRunTriggerSink;
import ai.core.server.event.DetachedAgentInvocationService;
import ai.core.server.event.EventCleanupJob;
import ai.core.server.event.EventDispatchJob;
import ai.core.server.event.EventSubscriptionConfig;
import ai.core.server.event.EventSubscriptionService;
import ai.core.server.event.ForkConsultationService;
import ai.core.server.event.PgEventDeliveryStore;
import ai.core.server.event.PgEventStore;
import ai.core.server.event.PgEventSubscriptionStore;
import ai.core.server.event.SessionTriggerSink;
import ai.core.server.event.SubjectTypeDescriptor;
import ai.core.server.event.SubjectTypeRegistry;
import ai.core.server.messaging.InProcessCommandHandler;
import ai.core.server.messaging.PgCommandQueue;
import ai.core.server.messaging.PodRegistry;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.run.AgentRunService;
import ai.core.server.run.AgentRunStore;
import ai.core.server.run.AgentRunner;
import ai.core.server.sandboxhub.RunAgentRegistry;
import ai.core.server.session.ChatMessageService;
import ai.core.server.session.SessionRegistry;
import ai.core.server.session.context.SessionContextService;
import core.framework.module.Module;

import java.time.Duration;

/**
 * Wires the runtime event subscription coordinator, sinks, scheduled dispatch/cleanup jobs,
 * command handler deduplication, and detached subagent invocation.
 *
 * @author stephen
 */
public class EventRuntimeModule extends Module {
    @Override
    protected void initialize() {
        var config = buildConfig();
        bind(config);

        var catalog = EventCatalog.defaultCatalog();
        bind(catalog);

        var subjectRegistry = buildSubjectRegistry();
        bind(subjectRegistry);

        var sessionSink = new SessionTriggerSink(
                bean(SessionRegistry.class), bean(SessionOwnershipRegistry.class),
                bean(PgCommandQueue.class), catalog, config);
        var sinkRegistry = buildSinkRegistry(sessionSink);
        bind(sinkRegistry);

        var coordinator = buildCoordinator(sinkRegistry, catalog, config);
        bind(coordinator);

        var subscriptionService = new EventSubscriptionService(
                bean(EventStore.class), bean(EventSubscriptionStore.class), bean(EventDeliveryStore.class),
                catalog, subjectRegistry, config);
        subscriptionService.setCoordinator(coordinator);
        bind(subscriptionService);

        var detachedService = new DetachedAgentInvocationService(
                bean(AgentDefinitionStore.class), bean(AgentRunStore.class),
                bean(AgentRunner.class), subscriptionService, config);
        bind(detachedService);

        scheduleJobsAndWire(coordinator, sessionSink, detachedService, config);
    }

    private EventTriggerSinkRegistry buildSinkRegistry(SessionTriggerSink sessionSink) {
        var sinkRegistry = new EventTriggerSinkRegistry();
        sinkRegistry.register(SubscriberKind.SESSION, sessionSink);
        sinkRegistry.register(SubscriberKind.AGENT, new AgentRunTriggerSink(bean(AgentRunService.class)));
        return sinkRegistry;
    }

    private EventSubscriptionCoordinator buildCoordinator(EventTriggerSinkRegistry sinkRegistry,
                                                          EventCatalog catalog,
                                                          EventSubscriptionConfig config) {
        var coordinatorConfig = new EventSubscriptionCoordinator.CoordinatorConfig(
                bean(PodRegistry.class).podId(), config.maxAttempts,
                Duration.ofSeconds(config.leaseSeconds), config.effectiveMaxCausalDepth(),
                config.maxTriggersPerCorrelation);
        return new EventSubscriptionCoordinator(
                bean(EventStore.class), bean(EventSubscriptionStore.class), bean(EventDeliveryStore.class),
                sinkRegistry, catalog, coordinatorConfig);
    }

    private void scheduleJobsAndWire(EventSubscriptionCoordinator coordinator,
                                     SessionTriggerSink sessionSink,
                                     DetachedAgentInvocationService detachedService,
                                     EventSubscriptionConfig config) {
        var dispatchJob = new EventDispatchJob(
                coordinator, bean(EventStore.class), bean(EventSubscriptionStore.class),
                bean(EventDeliveryStore.class), sessionSink, config);
        bind(dispatchJob);
        schedule().fixedRate("agent-event-dispatch", dispatchJob, Duration.ofSeconds(1));

        var cleanupJob = new EventCleanupJob(
                bean(PgEventDeliveryStore.class), bean(PgEventSubscriptionStore.class),
                bean(PgEventStore.class), config);
        bind(cleanupJob);
        schedule().fixedRate("agent-event-cleanup", cleanupJob, Duration.ofHours(1));

        bean(InProcessCommandHandler.class).setEventDeliveryStore(bean(EventDeliveryStore.class));
        bean(AgentRunLifecycleTransitions.class).setAfterCommitWake(dispatchJob::wakeMatching);
        bean(SubAgentAssembler.class).setDetachedAgentInvocationService(detachedService);
        bean(SubAgentAssembler.class).setForkConsultationService(new ForkConsultationService(
                bean(SubAgentAssembler.class), bean(SessionContextService.class), bean(ChatMessageService.class),
                bean(AgentRunStore.class), bean(RunAgentRegistry.class)));
    }

    private SubjectTypeRegistry buildSubjectRegistry() {
        var agentRunStore = bean(AgentRunStore.class);
        var agentRunService = bean(AgentRunService.class);
        var registry = new SubjectTypeRegistry();
        registry.register(new SubjectTypeDescriptor(
                EventTypes.SUBJECT_AGENT_RUN,
                false,
                runId -> agentRunStore.get(runId).isPresent(),
                runId -> agentRunStore.get(runId)
                        .map(run -> new SubjectTypeDescriptor.SubjectScope("user", run.userId, run.agentId))
                        .orElse(null),
                (ownerUserId, runId) -> agentRunService.requireReadable(runId, ownerUserId),
                runId -> agentRunStore.get(runId).map(r -> r.status != null ? r.status.name() : null).orElse(null)));
        return registry;
    }

    private EventSubscriptionConfig buildConfig() {
        var config = new EventSubscriptionConfig();
        config.subscriptionEnabled = boolProperty("sys.agent.events.subscription.enabled", true);
        config.dispatchEnabled = boolProperty("sys.agent.events.dispatch.enabled", true);
        config.eventRetentionDays = intProperty("sys.agent.events.retention.days", 14);
        config.terminalRetentionDays = intProperty("sys.agent.events.terminalRetention.days", 7);
        config.deadLetterRetentionDays = intProperty("sys.agent.events.deadLetterRetention.days", 30);
        config.maxCausalDepth = intProperty("sys.agent.events.maxCausalDepth", 4);
        config.maxTriggersPerCorrelation = intProperty("sys.agent.events.maxTriggersPerCorrelation", 16);
        config.maxActivePerOwner = intProperty("sys.agent.events.maxActivePerOwner", 32);
        config.maxActivePerTarget = intProperty("sys.agent.events.maxActivePerTarget", 32);
        return config;
    }

    private boolean boolProperty(String key, boolean defaultValue) {
        var raw = property(key).orElse(null);
        return raw == null || raw.isBlank() ? defaultValue : "true".equalsIgnoreCase(raw.trim());
    }

    private int intProperty(String key, int defaultValue) {
        var raw = property(key).orElse(null);
        return raw == null || raw.isBlank() ? defaultValue : Integer.parseInt(raw.trim());
    }
}
