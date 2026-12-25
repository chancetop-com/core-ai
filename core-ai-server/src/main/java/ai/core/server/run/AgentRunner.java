package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.CancelReason;
import ai.core.agent.MaxTurnsExceededException;
import ai.core.agent.NodeStatus;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.approval.ToolApprovalStore;
import ai.core.server.project.ProjectArtifactBinder;
import ai.core.server.channel.ChannelConfigStore;
import ai.core.server.channel.ChannelRegistry;
import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.ChannelTarget;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TriggerType;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.runtime.CapacityExceededException;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.sandbox.StagedFile;
import ai.core.server.sandboxhub.RunAgentRegistry;
import ai.core.server.session.SessionKnowledgeHelper;
import ai.core.server.skill.SkillService;
import ai.core.server.util.IdLists;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * @author stephen
 */
public class AgentRunner {
    private static final Logger LOGGER = LoggerFactory.getLogger(AgentRunner.class);
    private static final int RETRY_AFTER_SECONDS = 30;
    private static final int STALE_RUN_THRESHOLD_SECONDS = 1800;

    private final RunConcurrencyExecutor executorService = new RunConcurrencyExecutor();
    final ScheduledExecutorService timeoutScheduler = Executors.newScheduledThreadPool(1);
    public final RunQueueAdmission admission = executorService.admission;
    private RunChannelDelivery channelDelivery;
    private RunSandboxReleaseScheduler sandboxReleases;
    private AgentRunApprovalSupport approvalSupport;
    ToolApprovalService toolApprovalService;
    ToolApprovalStore toolApprovalStore;

    @Inject
    SandboxService sandboxService;
    @Inject
    SkillService skillService;
    @Inject
    ChannelConfigStore channelConfigStore;
    @Inject
    ChannelRegistry channelRegistry;
    @Inject
    AgentRunStore agentRunStore;
    @Inject
    AgentRunLifecycleTransitions lifecycleTransitions;
    @Inject
    ProjectArtifactBinder artifactBinder;
    @Inject
    LLMCallExecutor llmCallExecutor;
    @Inject
    AgentRunTracer tracer;
    @Inject
    AgentRunBuilder builder;
    @Inject
    RunAgentRegistry runAgents;
    @Inject
    SessionOwnershipRegistry ownershipRegistry;
    @Inject
    AgentRunCanceller runCanceller;
    @Inject
    RunCompletionRegistry completions = new RunCompletionRegistry();
    @Inject
    AgentRunIdempotencyService idempotency;

    void requireTrustedDefinitionSkills(AgentDefinition definition) {
        if (definition == null) return;
        if (definition.publishedConfig != null) {
            if (!AgentDependencyAccessPolicy.hasValidatedPublishedSkills(definition.publishedConfig)) {
                throw new IllegalArgumentException("agent is unavailable");
            }
            return;
        }
        var skillIds = IdLists.clean(definition.skillIds);
        if (!skillIds.isEmpty()) skillService.resolveAccessibleSkills(skillIds, definition.userId);
    }

    public String run(AgentDefinition definition, String input, TriggerType trigger) {
        return run(new RunParams(definition, input, trigger, null, null, null, null, null, null));
    }

    public String run(AgentDefinition definition, String input, TriggerType trigger, List<LLMCallRequest.Attachment> attachments) {
        return run(new RunParams(definition, input, trigger, null, null, null, null, null, attachments));
    }

    public String run(AgentDefinition definition, String input, TriggerType trigger, String scheduleId, Map<String, String> runtimeVariables) {
        return run(new RunParams(definition, input, trigger, null, scheduleId, runtimeVariables, null, null, null));
    }

    public String run(AgentDefinition definition, String input, TriggerType trigger, String scheduleId,
                      Map<String, String> runtimeVariables, ChannelTarget channel) {
        return run(new RunParams(definition, input, trigger, null, scheduleId, runtimeVariables, null, channel, null));
    }

    public String run(AgentDefinition definition, String input, TriggerType trigger, String scheduleId,
                      Map<String, String> runtimeVariables, WorkflowRunContext workflowContext) {
        return run(new RunParams(definition, input, trigger, null, scheduleId, runtimeVariables, workflowContext, null, null));
    }

    private String run(RunParams params) {
        return run(params, null);
    }

    String run(RunParams params, String idempotencyKey) {
        SessionKnowledgeHelper.requireNoKnowledgeForRun(params.definition());
        requireTrustedDefinitionSkills(params.definition());
        var resolvedVariables = new HashMap<String, Object>();
        if (params.runtimeVariables() != null) resolvedVariables.putAll(params.runtimeVariables());
        var runEntity = createRunRecord(params.definition(), params.input(), params.trigger(), params.scheduleId(), params.callerUserId());
        if (idempotencyKey != null) {
            requireCaller(params.callerUserId());
            return idempotency.submit(runEntity, params, idempotencyKey,
                () -> admitAndSubmit(runEntity, params.definition(), resolvedVariables, params.workflowContext(), params.channel(), params.attachments()));
        }
        agentRunStore.insert(runEntity);
        return admitAndSubmit(runEntity, params.definition(), resolvedVariables, params.workflowContext(), params.channel(), params.attachments());
    }

    public String runSubscriptionTrigger(AgentDefinition definition, String input, String callerUserId, String idempotencyKey) {
        requireCaller(callerUserId);
        SessionKnowledgeHelper.requireNoKnowledgeForRun(definition);
        requireTrustedDefinitionSkills(definition);
        if (admission.queueFull()) throw new CapacityExceededException("run_queue", RETRY_AFTER_SECONDS,
                "run queue is full (" + admission.queued() + " waiting), retry later");
        var runEntity = createRunRecord(definition, input, TriggerType.SUBSCRIPTION, null, callerUserId);
        runEntity.idempotencyKey = idempotencyKey;
        if (!agentRunStore.insertIfIdempotencyAbsent(runEntity)) return agentRunStore.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> new IllegalStateException("idempotent run missing, key=" + idempotencyKey)).id;
        return admitAndSubmit(runEntity, definition, new HashMap<>(), null, null, null);
    }

    public String submitPreparedRun(AgentRun runEntity, AgentDefinition definition) {
        SessionKnowledgeHelper.requireNoKnowledgeForRun(definition);
        requireTrustedDefinitionSkills(definition);
        return admitAndSubmit(runEntity, definition, new HashMap<>(), null, null, null);
    }

    private String admitAndSubmit(AgentRun runEntity, AgentDefinition definition, Map<String, Object> resolvedVariables,
                                  WorkflowRunContext workflowContext, ChannelTarget channel, List<LLMCallRequest.Attachment> attachments) {
        rejectWhenRunQueueFull(runEntity);
        var runId = runEntity.id;
        var traceContext = workflowContext == null ? null : workflowContext.trace();
        var stagedFiles = workflowContext == null ? List.<StagedFile>of() : workflowContext.stagedFiles();
        try {
            var signal = completions.route(runId, ownershipRegistry, timeoutScheduler);
            if (ownershipRegistry != null && isCancelled(runId)) {
                completions.complete(runId);
                return runId;
            }
            artifactBinder.bindRun(runEntity);
            var sandboxConfig = sandboxService.getEffectiveConfig(definition);
            boolean staged = stagedFiles != null && !stagedFiles.isEmpty();
            if (staged) for (var file : stagedFiles) sandboxService.addStagedFile(runId, file);
            var sandbox = sandboxService.createSandbox(sandboxConfig, runId, definition.userId);
            var execParams = new ExecuteAsyncParams(runEntity, definition, sandbox, resolvedVariables, traceContext, channel, staged, attachments);
            executorService.submit(() -> executeAsync(execParams), signal).whenComplete((result, error) -> finishSubmission(runEntity, error));
        } catch (RejectedExecutionException e) {
            rejectRun(runEntity, "run_queue");
            completions.complete(runId);
            if (!timeoutScheduler.isShutdown()) sandboxReleases().schedule(runId, runEntity.triggeredBy);
            throw new CapacityExceededException("run_queue", RETRY_AFTER_SECONDS, "run queue is full, retry later", e);
        } catch (Exception e) {
            finishSubmission(runEntity, e);
            throw e;
        }
        return runId;
    }

    private void finishSubmission(AgentRun run, Throwable error) {
        try {
            if (error != null) markRunFailedIfUnfinished(run, error);
        } finally {
            completions.complete(run.id);
            if (!timeoutScheduler.isShutdown()) sandboxReleases().schedule(run.id, run.triggeredBy == null ? TriggerType.MANUAL : run.triggeredBy);
        }
    }

    public String runAs(AgentDefinition definition, String input, TriggerType trigger, String callerUserId) {
        return runAs(definition, input, trigger, callerUserId, null, null);
    }

    public String runAs(AgentDefinition definition, String input, TriggerType trigger, String callerUserId,
                        List<LLMCallRequest.Attachment> attachments) {
        return runAs(definition, input, trigger, callerUserId, null, attachments);
    }

    // run attributed to the caller user with runtime variables injected into tool arguments
    // (used by the project agent: project_id is auto-injected into every tool call)
    public String runAs(AgentDefinition definition, String input, TriggerType trigger, String callerUserId, Map<String, String> runtimeVariables) {
        return runAs(definition, input, trigger, callerUserId, runtimeVariables, null);
    }

    public String runAs(AgentDefinition definition, String input, TriggerType trigger, String callerUserId,
                        Map<String, String> variables, List<LLMCallRequest.Attachment> attachments) {
        requireCaller(callerUserId);
        return run(new RunParams(definition, input, trigger, callerUserId, null, variables, null, null, attachments));
    }

    private void requireCaller(String callerUserId) {
        if (callerUserId == null || callerUserId.isBlank()) throw new IllegalArgumentException("caller user id is required");
    }

    public void setToolApproval(ToolApprovalService approvalService, ToolApprovalStore approvalStore) {
        this.toolApprovalService = approvalService;
        this.toolApprovalStore = approvalStore;
    }

    AgentRunApprovalSupport approvalSupport() {
        if (approvalSupport == null) approvalSupport = new AgentRunApprovalSupport(this);
        return approvalSupport;
    }

    private void executeAsync(ExecuteAsyncParams params) {
        if (!markRunning(params.runEntity())) {
            LOGGER.info("run is no longer pending, skip execution, runId={}", params.runEntity().id);
            return;
        }
        if (params.staged() && params.sandbox() != null) {
            sandboxService.ensurePendingFilesUploaded(params.runEntity().id);
        }
        execute(params);
        if (params.channel() != null && params.runEntity().status != RunStatus.WAITING_APPROVAL) {
            channelDelivery().send(params.runEntity(), params.channel());
        }
    }

    private void execute(ExecuteAsyncParams params) {
        if (params.definition().type == DefinitionType.LLM_CALL) {
            executeLLMCall(params.runEntity(), params.definition(), params.traceContext(), params.attachments());
        } else {
            executeAgent(params);
        }
    }

    private void executeAgent(ExecuteAsyncParams params) {
        var runEntity = params.runEntity();
        var definition = params.definition();
        var sandbox = params.sandbox();
        var completed = new AtomicBoolean(false);
        Agent agent = null;
        try {
            agent = builder.buildAgent(runEntity, definition, sandbox, params.resolvedVariables(), params.attachments());
            runCanceller.register(runEntity.id, agent);
            if (isCancelled(runEntity.id)) {
                LOGGER.info("run cancelled before the agent started, runId={}", runEntity.id);
                return;
            }
            if (sandbox != null) runAgents.register(runEntity.id, agent);
            var timeoutSeconds = RunTimeouts.seconds(definition);
            var timeout = scheduleTimeout(runEntity, agent, timeoutSeconds, completed);
            runWithTimeout(params, agent, timeout, completed);
        } catch (Exception e) {
            if (agent != null && unwrapCause(e) instanceof MaxTurnsExceededException maxTurnsEx) {
                if (completed.compareAndSet(false, true)) {
                    builder.updateRunStatus(runEntity, RunStatus.COMPLETED, agent.getOutput(), "max turns reached: " + maxTurnsEx.maxTurns, agent);
                }
                return;
            }
            if (completed.compareAndSet(false, true)) {
                LOGGER.error("agent run failed, runId={}", runEntity.id, e);
                builder.updateRunStatus(runEntity, RunStatus.FAILED, null, AgentRunErrors.message(e), AgentRunErrors.stackTrace(e), agent);
            }
        } finally {
            runCanceller.unregister(runEntity.id);
            if (agent != null) runAgents.unregister(runEntity.id);
        }
    }

    private void runWithTimeout(ExecuteAsyncParams params, Agent agent, ScheduledFuture<?> timeout, AtomicBoolean completed) {
        var runEntity = params.runEntity();
        var definition = params.definition();
        try {
            var output = tracer.runAgentWithTrace(runEntity, definition, agent, params.traceContext());
            if (!completed.compareAndSet(false, true)) return;
            if (agent.getNodeStatus() == NodeStatus.WAITING_FOR_USER_APPROVAL) {
                if (!approvalSupport().parkPausedRun(new AgentRunApprovalSupport.ParkRequest(
                        runEntity, definition, agent, params.resolvedVariables(), params.attachments(), params.channel(), 0))) {
                    builder.updateRunStatus(runEntity, RunStatus.FAILED, null, "APPROVAL_PERSIST_FAILED", agent);
                }
                return;
            }
            builder.updateRunStatus(runEntity, RunStatus.COMPLETED, output, null, agent);
            completions.complete(runEntity.id);
            builder.extractDatasetRecords(output, definition, runEntity.id, runEntity.agentId, runEntity.startedAt);
        } finally {
            timeout.cancel(false);
        }
    }

    private void executeLLMCall(AgentRun runEntity, AgentDefinition definition, WorkflowTraceContext traceContext, List<LLMCallRequest.Attachment> attachments) {
        try {
            var result = tracer.runLLMCallWithTrace(runEntity, definition, traceContext, llmCallExecutor, attachments);
            var config = definition.publishedConfig;
            var systemPrompt = config != null && config.systemPromptId != null ? null : "llm_call";
            runEntity.status = RunStatus.COMPLETED;
            runEntity.output = result.output();
            runEntity.completedAt = ZonedDateTime.now();
            runEntity.transcript = builder.buildLLMCallTranscript(systemPrompt, runEntity.input, result.output());
            if (!transitions().completeLlmCallInTransaction(runEntity)) {
                LOGGER.info("llm run already finished, keep its terminal status, runId={}", runEntity.id);
                return;
            }
            completions.complete(runEntity.id);
            builder.extractDatasetRecords(result.output(), definition, runEntity.id, runEntity.agentId, runEntity.startedAt);
        } catch (Exception e) {
            LOGGER.error("llm run failed, runId={}", runEntity.id, e);
            builder.updateRunStatus(runEntity, RunStatus.FAILED, null, AgentRunErrors.message(e), AgentRunErrors.stackTrace(e), null);
        }
    }

    private void markRunFailedIfUnfinished(AgentRun runEntity, Throwable error) {
        var cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        var latest = agentRunStore.get(runEntity.id).orElse(runEntity);
        if (latest.status != RunStatus.RUNNING && latest.status != RunStatus.PENDING) return;
        LOGGER.error("agent run failed asynchronously, runId={}", latest.id, cause);
        builder.updateRunStatus(latest, RunStatus.FAILED, null, AgentRunErrors.message(cause), AgentRunErrors.stackTrace(cause), null);
    }

    public void shutdown() {
        executorService.shutdown(timeoutScheduler);
    }
    public void cancel(String runId) {
        runCanceller.cancel(runId);
    }
    private boolean isCancelled(String runId) {
        return agentRunStore.get(runId).filter(run -> run.status == RunStatus.CANCELLED).isPresent();
    }
    public boolean isRunning(String agentId, String scheduleId) {
        var query = new AgentRunQuery();
        query.agentId = agentId;
        query.scheduleId = scheduleId;
        query.statuses = List.of(RunStatus.RUNNING, RunStatus.PENDING);
        query.from = ZonedDateTime.now().minusSeconds(STALE_RUN_THRESHOLD_SECONDS);
        query.limit = 1;
        if (agentRunStore.findOne(query).isPresent()) return true;
        var waiting = new AgentRunQuery();
        waiting.agentId = agentId;
        waiting.scheduleId = scheduleId;
        waiting.status = RunStatus.WAITING_APPROVAL;
        waiting.limit = 1;
        return agentRunStore.findOne(waiting).isPresent();
    }

    public int activeRunCount() {
        return executorService.activeCount();
    }

    public int queuedRunCount() {
        return admission.queued();
    }

    public long rejectedRunTotal() {
        return admission.rejectedTotal();
    }

    private void rejectWhenRunQueueFull(AgentRun runEntity) {
        if (!admission.queueFull()) return;
        var queued = admission.queued();
        rejectRun(runEntity, "run_queue");
        throw new CapacityExceededException("run_queue", RETRY_AFTER_SECONDS, "run queue is full (" + queued + " waiting), retry later");
    }

    private void rejectRun(AgentRun runEntity, String scope) {
        admission.recordRejection();
        transitions().rejectInTransaction(runEntity, scope);
        LOGGER.warn("run rejected by runtime admission, runId={}, scope={}, queued={}", runEntity.id, scope, admission.queued());
    }

    private boolean markRunning(AgentRun runEntity) {
        var startedAt = ZonedDateTime.now();
        if (!transitions().markRunningInTransaction(runEntity.id, startedAt)) return false;
        runEntity.status = RunStatus.RUNNING;
        runEntity.startedAt = startedAt;
        return true;
    }

    AgentRunLifecycleTransitions transitions() {
        return lifecycleTransitions != null ? lifecycleTransitions : AgentRunLifecycleTransitions.withoutEvents(agentRunStore);
    }

    RunChannelDelivery channelDelivery() {
        if (channelDelivery == null) channelDelivery = new RunChannelDelivery(channelConfigStore, channelRegistry);
        return channelDelivery;
    }

    RunSandboxReleaseScheduler sandboxReleases() {
        if (sandboxReleases == null) sandboxReleases = new RunSandboxReleaseScheduler(sandboxService, timeoutScheduler);
        return sandboxReleases;
    }

    ScheduledFuture<?> scheduleTimeout(AgentRun runEntity, Agent agent, int timeoutSeconds, AtomicBoolean completed) {
        return timeoutScheduler.schedule(() -> {
            if (!completed.compareAndSet(false, true)) return;
            completions.completeAfter(runEntity.id, () -> {
                agent.cancel(CancelReason.TIMEOUT);
                builder.updateRunStatus(runEntity, RunStatus.TIMEOUT, null, "execution timed out after " + timeoutSeconds + "s", agent);
            });
        }, timeoutSeconds, TimeUnit.SECONDS);
    }

    AgentRun createRunRecord(AgentDefinition definition, String input, TriggerType trigger, String scheduleId,
                             String callerUserId) {
        var entity = new AgentRun();
        entity.id = UUID.randomUUID().toString();
        entity.agentId = definition.id;
        entity.userId = callerUserId != null && !callerUserId.isBlank() ? callerUserId : definition.userId;
        entity.triggeredBy = trigger;
        entity.status = RunStatus.PENDING;
        entity.input = input;
        entity.scheduleId = scheduleId;
        entity.startedAt = ZonedDateTime.now();
        entity.queuedAt = entity.startedAt;
        return entity;
    }

    Throwable unwrapCause(Throwable e) {
        Throwable cause = e.getCause();
        return cause != null ? cause : e;
    }
}

