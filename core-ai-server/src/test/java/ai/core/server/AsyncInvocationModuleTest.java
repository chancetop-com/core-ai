package ai.core.server;

import ai.core.server.async.AsyncInboxStore;
import ai.core.server.async.AsyncInvocationService;
import ai.core.server.async.AsyncInvocationStore;
import ai.core.server.async.AsyncInvocationWorker;
import ai.core.server.async.AsyncKafkaControlStore;
import ai.core.server.async.AsyncKafkaPodStore;
import ai.core.server.async.AsyncOutboxStore;
import ai.core.server.async.AsyncTransactionRunner;
import ai.core.server.async.kafka.AdminKafkaService;
import ai.core.server.async.kafka.KafkaRuntimeSupervisor;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.AgentNameResolutionService;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.user.UserStore;
import ai.core.server.file.FileService;
import ai.core.server.gateway.GatewaySecretProtector;
import ai.core.server.messaging.InProcessCommandHandler;
import ai.core.server.messaging.PodRegistry;
import ai.core.server.messaging.RpcClient;
import ai.core.server.run.AgentRunExecutionCore;
import ai.core.server.run.AgentRunService;
import ai.core.server.run.AgentRunStore;
import ai.core.server.trace.TraceStore;
import ai.core.server.web.CapabilitiesWebServiceImpl;
import core.framework.internal.log.LogManager;
import core.framework.internal.module.ModuleContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;

/**
 * Verifies core-ng bean construction, dependency injection, scheduling, and WebService API
 * contract registration for {@link AsyncInvocationModule}.
 *
 * @author xander
 */
class AsyncInvocationModuleTest {
    @Test
    void initializesAllAsyncBeansAndWebServicesUnderCoreNg() {
        var module = new TestAsyncInvocationModule();
        module.initialize();

        assertNotNull(module.bean(AsyncInvocationWorker.class));
        assertNotNull(module.bean(AsyncInvocationService.class));
        assertNotNull(module.bean(AdminKafkaService.class));
        assertNotNull(module.bean(KafkaRuntimeSupervisor.class));
    }

    private static final class TestAsyncInvocationModule extends AsyncInvocationModule {
        TestAsyncInvocationModule() {
            context = new ModuleContext(new LogManager());
            context.bind(AsyncInvocationStore.class, null, mock(AsyncInvocationStore.class));
            context.bind(AsyncOutboxStore.class, null, mock(AsyncOutboxStore.class));
            context.bind(AsyncKafkaControlStore.class, null, mock(AsyncKafkaControlStore.class));
            context.bind(AsyncKafkaPodStore.class, null, mock(AsyncKafkaPodStore.class));
            context.bind(AsyncInboxStore.class, null, mock(AsyncInboxStore.class));
            context.bind(AsyncTransactionRunner.class, null, mock(AsyncTransactionRunner.class));
            context.bind(AgentRunStore.class, null, mock(AgentRunStore.class));
            context.bind(AgentRunLifecycleTransitions.class, null, mock(AgentRunLifecycleTransitions.class));
            context.bind(AgentDefinitionStore.class, null, mock(AgentDefinitionStore.class));
            context.bind(AgentNameResolutionService.class, null, mock(AgentNameResolutionService.class));
            context.bind(UserStore.class, null, mock(UserStore.class));
            context.bind(PermissionService.class, null, mock(PermissionService.class));
            context.bind(ApiUserQuotaService.class, null, mock(ApiUserQuotaService.class));
            context.bind(FileService.class, null, mock(FileService.class));
            context.bind(AgentRunExecutionCore.class, null, mock(AgentRunExecutionCore.class));
            context.bind(PodRegistry.class, null, mock(PodRegistry.class));
            context.bind(RpcClient.class, null, mock(RpcClient.class));
            context.bind(InProcessCommandHandler.class, null, mock(InProcessCommandHandler.class));
            context.bind(AgentRunService.class, null, mock(AgentRunService.class));
            context.bind(TraceStore.class, null, mock(TraceStore.class));
            context.bind(GatewaySecretProtector.class, null, new GatewaySecretProtector("test-secret-key"));
            context.bind(CapabilitiesWebServiceImpl.class, null, mock(CapabilitiesWebServiceImpl.class));
        }
    }
}
