package ai.core.server;

import ai.core.server.a2a.ServerA2AService;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.approval.ApprovalResumeDispatcher;
import ai.core.server.approval.ToolApprovalCleanupJob;
import ai.core.server.approval.ToolApprovalExpiryJob;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.approval.ToolApprovalStore;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.async.AsyncInvocationFinalizer;
import ai.core.server.async.AsyncInvocationService;
import ai.core.server.async.AsyncInvocationStore;
import ai.core.server.async.AsyncInvocationWorker;
import ai.core.server.async.AsyncLeaseReaperJob;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.messaging.InProcessCommandHandler;
import ai.core.server.messaging.SessionCommandApprovalHelper;
import ai.core.server.run.AgentRunApprovalHostAdapter;
import ai.core.server.run.AgentRunService;
import ai.core.server.run.AgentRunner;
import ai.core.server.session.AgentSessionManager;
import ai.core.server.session.ChatMessageService;
import ai.core.server.session.SessionApprovalHostAdapter;
import ai.core.server.session.SessionApprovalWiring;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.web.AgentSessionWebServiceImpl;
import ai.core.server.web.SessionWebApprovalBridge;
import core.framework.db.Database;
import core.framework.module.Module;

import java.time.Duration;

/**
 * Wires host adapters, background resume dispatcher, expiry job, and retention cleanup job
 * for tool call user approvals after all execution runtimes are initialized.
 *
 * @author Stephen
 */
public class ToolApprovalRuntimeModule extends Module {
    @Override
    protected void initialize() {
        var approvalService = bean(ToolApprovalService.class);
        var approvalStore = bean(ToolApprovalStore.class);
        var asyncStore = bean(AsyncInvocationStore.class);
        var asyncWorker = bean(AsyncInvocationWorker.class);
        var asyncFinalizer = bean(AsyncInvocationFinalizer.class);
        var asyncService = bean(AsyncInvocationService.class);
        var publicUrls = bean(PublicUrlConfiguration.class);
        var serverA2AService = bean(ServerA2AService.class);

        bean(AgentRunLifecycleTransitions.class).setToolApprovalService(approvalService);
        bean(AgentRunner.class).setToolApproval(approvalService, approvalStore);
        bean(AgentRunService.class).setToolApprovalService(approvalService);
        asyncWorker.setToolApproval(approvalService, approvalStore);
        asyncService.setToolApproval(approvalService, publicUrls);
        bean(AsyncLeaseReaperJob.class).setToolApprovalStore(approvalStore);
        serverA2AService.setToolApprovalService(approvalService);

        var sessionWiring = new SessionApprovalWiring(approvalService, approvalStore,
                bean(ToolRegistryService.class), bean(ChatMessageService.class),
                bean(AgentDefinitionStore.class), bean(Database.class));
        sessionWiring.setActiveA2ATaskIdResolver(serverA2AService::activeTaskIdForSession);
        bean(AgentSessionManager.class).setSessionApprovalWiring(sessionWiring);

        var agentRunAdapter = bind(AgentRunApprovalHostAdapter.class);
        agentRunAdapter.setAsyncInvocationSupport(asyncStore, asyncFinalizer);

        var sessionAdapter = bind(SessionApprovalHostAdapter.class);
        sessionAdapter.setServerA2AService(serverA2AService);
        onShutdown(sessionAdapter::shutdown);

        bean(InProcessCommandHandler.class).setSessionApprovalHelper(
                new SessionCommandApprovalHelper(approvalService, sessionAdapter));
        bean(AgentSessionWebServiceImpl.class).setApprovalBridge(
                new SessionWebApprovalBridge(approvalService, publicUrls));

        var dispatcher = bind(ApprovalResumeDispatcher.class);
        dispatcher.registerAdapter(agentRunAdapter);
        dispatcher.registerAdapter(sessionAdapter);
        onShutdown(dispatcher::shutdown);

        var expiryJob = bind(ToolApprovalExpiryJob.class);
        expiryJob.registerAdapter(agentRunAdapter);
        expiryJob.registerAdapter(sessionAdapter);
        expiryJob.setAsyncInvocationStore(asyncStore);
        expiryJob.setResumeWakeCallback(dispatcher::wake);
        expiryJob.setAsyncPollerWakeCallback(asyncWorker::wakePoller);

        approvalService.setResumeWakeCallback(dispatcher::wake);
        approvalService.setAsyncPollerWakeCallback(asyncWorker::wakePoller);

        schedule().fixedRate("approval-resume-dispatcher", dispatcher, Duration.ofSeconds(1));
        schedule().fixedRate("tool-approval-expiry", expiryJob, Duration.ofSeconds(15));
        schedule().fixedRate("tool-approval-cleanup", bind(ToolApprovalCleanupJob.class), Duration.ofHours(24));
    }
}
