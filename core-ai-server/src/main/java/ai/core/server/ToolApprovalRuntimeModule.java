package ai.core.server;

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
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.run.AgentRunApprovalHostAdapter;
import ai.core.server.run.AgentRunService;
import ai.core.server.run.AgentRunner;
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

        bean(AgentRunLifecycleTransitions.class).setToolApprovalService(approvalService);
        bean(AgentRunner.class).setToolApproval(approvalService, approvalStore);
        bean(AgentRunService.class).setToolApprovalService(approvalService);
        asyncWorker.setToolApproval(approvalService, approvalStore);
        asyncService.setToolApproval(approvalService, publicUrls);

        var agentRunAdapter = bind(AgentRunApprovalHostAdapter.class);
        agentRunAdapter.setAsyncInvocationSupport(asyncStore, asyncFinalizer);

        var dispatcher = bind(ApprovalResumeDispatcher.class);
        dispatcher.registerAdapter(agentRunAdapter);
        onShutdown(dispatcher::shutdown);

        var expiryJob = bind(ToolApprovalExpiryJob.class);
        expiryJob.registerAdapter(agentRunAdapter);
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
