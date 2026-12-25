package ai.core.server;

import ai.core.event.EventCatalog;
import ai.core.event.EventDeliveryStore;
import ai.core.event.EventStore;
import ai.core.event.EventSubscriptionCoordinator;
import ai.core.event.EventSubscriptionStore;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.SubAgentAssembler;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.event.DetachedAgentInvocationService;
import ai.core.server.event.EventCleanupJob;
import ai.core.server.event.EventDispatchJob;
import ai.core.server.event.EventSubscriptionService;
import ai.core.server.event.PgEventDeliveryStore;
import ai.core.server.event.PgEventStore;
import ai.core.server.event.PgEventSubscriptionStore;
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
import core.framework.internal.log.LogManager;
import core.framework.internal.module.ModuleContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies core-ng bean construction, dependency injection, and job registration for
 * {@link EventRuntimeModule}.
 *
 * @author stephen
 */
class EventModuleTest {
    @Test
    void initializesAllEventRuntimeBeansUnderCoreNg() {
        var module = new TestEventRuntimeModule();
        module.initialize();

        assertNotNull(module.bean(EventCatalog.class));
        assertNotNull(module.bean(EventSubscriptionCoordinator.class));
        assertNotNull(module.bean(EventSubscriptionService.class));
        assertNotNull(module.bean(DetachedAgentInvocationService.class));
        assertNotNull(module.bean(EventDispatchJob.class));
        assertNotNull(module.bean(EventCleanupJob.class));
    }

    private static final class TestEventRuntimeModule extends EventRuntimeModule {
        TestEventRuntimeModule() {
            context = new ModuleContext(new LogManager());
            var pgEventStore = mock(PgEventStore.class);
            var pgSubStore = mock(PgEventSubscriptionStore.class);
            var pgDeliveryStore = mock(PgEventDeliveryStore.class);
            context.bind(PgEventStore.class, null, pgEventStore);
            context.bind(EventStore.class, null, pgEventStore);
            context.bind(PgEventSubscriptionStore.class, null, pgSubStore);
            context.bind(EventSubscriptionStore.class, null, pgSubStore);
            context.bind(PgEventDeliveryStore.class, null, pgDeliveryStore);
            context.bind(EventDeliveryStore.class, null, pgDeliveryStore);
            context.bind(AgentRunStore.class, null, mock(AgentRunStore.class));
            context.bind(AgentRunService.class, null, mock(AgentRunService.class));
            context.bind(AgentRunner.class, null, mock(AgentRunner.class));
            context.bind(AgentDefinitionStore.class, null, mock(AgentDefinitionStore.class));
            context.bind(SessionRegistry.class, null, mock(SessionRegistry.class));
            context.bind(SessionOwnershipRegistry.class, null, mock(SessionOwnershipRegistry.class));
            context.bind(PgCommandQueue.class, null, mock(PgCommandQueue.class));
            var podRegistry = mock(PodRegistry.class);
            when(podRegistry.podId()).thenReturn("pod-test-1");
            context.bind(PodRegistry.class, null, podRegistry);
            context.bind(InProcessCommandHandler.class, null, mock(InProcessCommandHandler.class));
            context.bind(AgentRunLifecycleTransitions.class, null, mock(AgentRunLifecycleTransitions.class));
            context.bind(SubAgentAssembler.class, null, mock(SubAgentAssembler.class));
            context.bind(SessionContextService.class, null, mock(SessionContextService.class));
            context.bind(ChatMessageService.class, null, mock(ChatMessageService.class));
            context.bind(RunAgentRegistry.class, null, mock(RunAgentRegistry.class));
        }
    }
}
