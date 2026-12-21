package ai.core.server;

import ai.core.api.server.async.AdminKafkaWebService;
import ai.core.api.server.async.AsyncInvocationWebService;
import ai.core.server.async.AsyncAdmissionService;
import ai.core.server.async.AsyncInvocationFinalizer;
import ai.core.server.async.AsyncInvocationService;
import ai.core.server.async.AsyncInvocationWorker;
import ai.core.server.async.AsyncKafkaControlStore;
import ai.core.server.async.AsyncLeaseReaperJob;
import ai.core.server.async.kafka.AdminKafkaService;
import ai.core.server.async.kafka.AsyncOutboxDispatcher;
import ai.core.server.async.kafka.KafkaConnectionTester;
import ai.core.server.async.kafka.KafkaIngressProcessor;
import ai.core.server.async.kafka.KafkaIngressRunner;
import ai.core.server.async.kafka.KafkaRuntimeSupervisor;
import ai.core.server.messaging.InProcessCommandHandler;
import ai.core.server.run.AgentRunCanceller;
import ai.core.server.run.AgentRunService;
import ai.core.server.web.AdminKafkaWebServiceImpl;
import ai.core.server.web.AsyncInvocationWebServiceImpl;
import ai.core.server.web.CapabilitiesWebServiceImpl;
import core.framework.module.Module;

import java.time.Duration;

/**
 * Wires durable asynchronous invocation services, worker pool, lease reaper, cross-pod cancel RPC,
 * Admin Kafka control plane, runtime supervisor, outbound outbox dispatcher, inbound Kafka runner,
 * and HTTP endpoints.
 *
 * @author xander
 */
public class AsyncInvocationModule extends Module {
    @Override
    protected void initialize() {
        bind(AsyncAdmissionService.class);
        var finalizer = bind(AsyncInvocationFinalizer.class);
        var worker = bind(AsyncInvocationWorker.class);
        onStartup(worker::start);
        onShutdown(worker::stop);

        var service = bind(AsyncInvocationService.class);
        bean(InProcessCommandHandler.class).setAsyncInvocationCancelHandler(worker::cancelLocal);
        bean(InProcessCommandHandler.class).setAgentRunCancelHandler(runId -> bean(AgentRunCanceller.class).cancelLocal(runId));
        bean(AgentRunService.class).setManagedRunCancelHandler(service::cancelManagedRunById);

        bind(KafkaConnectionTester.class);
        var outboxDispatcher = bind(AsyncOutboxDispatcher.class);
        finalizer.setOutboxWakeCallback(outboxDispatcher::wake);
        bind(KafkaIngressProcessor.class);
        var ingressRunner = bind(KafkaIngressRunner.class);

        var supervisor = bind(KafkaRuntimeSupervisor.class);
        supervisor.setOutboundChannel(outboxDispatcher);
        supervisor.setInboundChannel(ingressRunner);
        onStartup(supervisor::start);
        onShutdown(supervisor::stop);
        bind(AdminKafkaService.class);

        bean(CapabilitiesWebServiceImpl.class).setAsyncKafkaControlStore(bean(AsyncKafkaControlStore.class));

        schedule().fixedRate("async-lease-reaper", bind(AsyncLeaseReaperJob.class), Duration.ofSeconds(15));
        api().service(AsyncInvocationWebService.class, bind(AsyncInvocationWebServiceImpl.class));
        api().service(AdminKafkaWebService.class, bind(AdminKafkaWebServiceImpl.class));
    }
}
