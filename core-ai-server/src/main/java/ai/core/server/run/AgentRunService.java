package ai.core.server.run;

import ai.core.server.agent.AgentDefinitionStore;

import ai.core.api.server.run.AgentCallRequest;
import ai.core.api.server.run.AgentCallResponse;
import ai.core.api.server.run.AgentRunDetailView;
import ai.core.api.server.run.AgentRunView;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.api.server.run.LLMCallResponse;
import ai.core.api.server.run.ListRunsRequest;
import ai.core.api.server.run.ListRunsResponse;
import ai.core.api.server.run.TriggerRunRequest;
import ai.core.api.server.run.TriggerRunResponse;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.approval.ToolApprovalViewMapper;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TriggerType;
import ai.core.server.file.FileService;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.skill.SkillService;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.service.TraceAgentRunLink;
import ai.core.server.util.IdLists;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

/**
 * @author stephen
 */
public class AgentRunService {
    private static final int CALL_WAIT_GRACE_SECONDS = 60;
    private static final int MAX_CALL_WAIT_SECONDS = 600;
    private static final long CALL_POLL_INTERVAL_MILLIS = 1000;
    private static final String DIRECT_CALL_SOURCE = "api";

    int callWaitGraceSeconds = CALL_WAIT_GRACE_SECONDS;
    long callPollIntervalMillis = CALL_POLL_INTERVAL_MILLIS;
    private volatile Predicate<String> managedRunCancelHandler;
    private volatile ToolApprovalService toolApprovalService;

    @Inject
    AgentRunner agentRunner;
    @Inject
    RunCompletionRegistry completions = new RunCompletionRegistry();
    @Inject
    LLMCallExecutor llmCallExecutor;
    @Inject
    AgentRunTracer agentRunTracer;
    @Inject
    AgentDefinitionStore agentDefinitionStore;
    @Inject
    AgentRunStore agentRunStore;
    @Inject
    FileService fileService;
    @Inject
    PublicUrlConfiguration publicUrlConfiguration;
    @Inject
    SkillService skillService;
    @Inject
    PermissionService permissionService;
    @Inject
    ApiUserQuotaService apiUserQuotaService;
    @Inject
    PersonalAssistantService personalAssistantService;
    @Inject
    TraceStore traceStore;

    public TriggerRunResponse trigger(String agentId, TriggerRunRequest request, String callerUserId) {
        var resolvedAgentId = personalAssistantService.resolve(agentId, callerUserId);
        permissionService.check(callerUserId, PermissionService.RESOURCE_TYPE_AGENT, resolvedAgentId);
        apiUserQuotaService.checkQuota(callerUserId);
        var source = agentDefinitionStore.get(resolvedAgentId).orElse(null);
        var definition = AgentDependencyAccessPolicy.executableTopLevelAgent(
            source, callerUserId);
        requireAccessibleEditableSkills(source, definition, callerUserId);

        AgentRunIdempotencyService.validate(request.runtimeVariables, request.idempotencyKey);
        var input = request.input != null ? request.input : resolveInputTemplate(definition);
        var runId = start(definition, input, callerUserId, request.runtimeVariables, request.attachments, request.idempotencyKey);

        var response = new TriggerRunResponse();
        response.runId = runId;
        response.status = RunStatusViews.of(RunStatus.PENDING.name());
        return response;
    }

    public String triggerFromSubscription(String agentId, String renderedPrompt, String callerUserId, String deliveryId) {
        var resolvedAgentId = personalAssistantService.resolve(agentId, callerUserId);
        permissionService.check(callerUserId, PermissionService.RESOURCE_TYPE_AGENT, resolvedAgentId);
        apiUserQuotaService.checkQuota(callerUserId);
        var source = agentDefinitionStore.get(resolvedAgentId).orElse(null);
        var definition = AgentDependencyAccessPolicy.executableTopLevelAgent(source, callerUserId);
        requireAccessibleEditableSkills(source, definition, callerUserId);
        return agentRunner.runSubscriptionTrigger(definition, renderedPrompt, callerUserId, deliveryId);
    }

    public ListRunsResponse listByAgent(String agentId, ListRunsRequest request, String callerUserId) {
        var apiCaller = isApiCaller(callerUserId);
        if (apiCaller) {
            permissionService.check(callerUserId, PermissionService.RESOURCE_TYPE_AGENT, agentId);
        }
        var query = new AgentRunQuery();
        query.agentId = agentId;
        if (request.status != null && !request.status.isBlank()) {
            query.status = parseStatus(request.status);
        }
        if (!canReadAgentRuns(callerUserId, agentId)) {
            query.userId = callerUserId;
        }
        query.limit = request.limit != null ? request.limit : 20;

        var runs = agentRunStore.find(query);
        var response = new ListRunsResponse();
        response.runs = runs.stream().map(run -> toView(run, apiCaller)).toList();
        response.total = agentRunStore.count(query);
        return response;
    }

    public AgentRun requireReadable(String runId, String callerUserId) {
        var entity = requireRun(runId);
        checkRunAccess(entity, callerUserId);
        return entity;
    }

    public AgentRunDetailView get(String id, String callerUserId) {
        var entity = requireReadable(id, callerUserId);
        return toDetailView(entity, isApiCaller(callerUserId));
    }

    public LLMCallResponse llmCall(String id, LLMCallRequest request, String callerUserId) {
        permissionService.check(callerUserId, PermissionService.RESOURCE_TYPE_AGENT, id);
        apiUserQuotaService.checkQuota(callerUserId);
        var definition = AgentDependencyAccessPolicy.executablePublishedLlmCall(
            agentDefinitionStore.get(id).orElse(null), callerUserId);

        var result = directCall(definition, request.input, request.attachments, callerUserId);
        // direct LLM_CALL execution bypasses the agent node tree, so token usage never reaches the
        // ExecutionContext quota callback — meter the caller here instead
        apiUserQuotaService.recordUsage(callerUserId, result.inputTokens(), result.outputTokens());

        var response = new LLMCallResponse();
        response.output = result.output();
        response.tokenUsage = Map.of(
            "input", result.inputTokens(),
            "output", result.outputTokens()
        );
        return response;
    }

    public AgentCallResponse call(String agentId, AgentCallRequest request, String callerUserId) {
        var resolvedAgentId = personalAssistantService.resolve(agentId, callerUserId);
        permissionService.check(callerUserId, PermissionService.RESOURCE_TYPE_AGENT, resolvedAgentId);
        apiUserQuotaService.checkQuota(callerUserId);
        var source = agentDefinitionStore.get(resolvedAgentId).orElse(null);
        var definition = AgentDependencyAccessPolicy.executableTopLevelCallable(
            source, callerUserId);
        requireAccessibleEditableSkills(source, definition, callerUserId);

        AgentRunIdempotencyService.validate(request.runtimeVariables, request.idempotencyKey);
        if (request.waitTimeoutSeconds != null && request.waitTimeoutSeconds <= 0) throw new BadRequestException("wait_timeout_seconds must be positive");
        var input = request.input;
        if (definition.type == DefinitionType.LLM_CALL) {
            if (request.idempotencyKey != null) throw new BadRequestException("idempotency_key is only supported for AGENT runs");
            var result = directCall(definition, input, request.attachments, callerUserId);
            // direct LLM_CALL execution bypasses the agent node tree, so token usage never reaches
            // the ExecutionContext quota callback — meter the caller here instead
            apiUserQuotaService.recordUsage(callerUserId, result.inputTokens(), result.outputTokens());
            var response = new AgentCallResponse();
            response.status = RunStatusViews.of(RunStatus.COMPLETED.name());
            response.output = result.output();
            response.tokenUsage = Map.of("input", result.inputTokens(), "output", result.outputTokens());
            return response;
        }

        var runId = start(definition, input, callerUserId, request.runtimeVariables, request.attachments, request.idempotencyKey);
        long wait = request.waitTimeoutSeconds == null ? (long) RunTimeouts.seconds(definition) + callWaitGraceSeconds : request.waitTimeoutSeconds;
        return awaitRun(runId, Math.clamp(wait, 0, MAX_CALL_WAIT_SECONDS));
    }

    private LLMCallExecutor.Result directCall(AgentDefinition definition, String input,
                                              List<LLMCallRequest.Attachment> attachments, String caller) {
        return agentRunTracer.runDirectLLMCallWithTrace(DIRECT_CALL_SOURCE, caller, definition,
            span -> llmCallExecutor.execute(definition, input, attachments));
    }

    private String start(AgentDefinition definition, String input, String caller, Map<String, String> variables,
                         List<LLMCallRequest.Attachment> attachments, String key) {
        if (key != null) {
            var params = new RunParams(definition, input, TriggerType.MANUAL, caller, null, variables, null, null, attachments);
            return agentRunner.run(params, key);
        }
        if (variables != null) return agentRunner.runAs(definition, input, TriggerType.MANUAL, caller, variables, attachments);
        return agentRunner.runAs(definition, input, TriggerType.MANUAL, caller, attachments);
    }

    AgentCallResponse awaitRun(String runId, int waitSeconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(waitSeconds);
        AgentRun run = null;
        while (true) {
            var local = completions.future(runId);
            run = agentRunStore.get(runId).orElse(run);
            if (run != null && !isAwaitingCallReturn(run.status)) break;
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            try {
                if (local == null) {
                    TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(callPollIntervalMillis)));
                } else {
                    local.get(remaining, TimeUnit.NANOSECONDS);
                }
            } catch (TimeoutException e) {
                run = agentRunStore.get(runId).orElse(run);
                break;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (ExecutionException e) {
                throw new IllegalStateException("Run completion signal failed", e);
            }
        }
        var response = AgentRunViewMapper.toCallResponse(runId, run);
        if (run != null && run.status == RunStatus.WAITING_APPROVAL && toolApprovalService != null) {
            toolApprovalService.findPendingByHost(ApprovalHostType.AGENT_RUN, runId).ifPresent(pending -> {
                var issued = toolApprovalService.issueSyncCallCapabilityUrl(pending);
                response.pendingApproval = ToolApprovalViewMapper.toPendingView(
                        pending, publicUrlConfiguration, issued.authUrl());
            });
        }
        return response;
    }

    private boolean isAwaitingCallReturn(RunStatus status) {
        return status == RunStatus.PENDING || status == RunStatus.RUNNING || status == RunStatus.PAUSED;
    }

    private boolean isCancellable(RunStatus status) {
        return status == RunStatus.PENDING || status == RunStatus.RUNNING
                || status == RunStatus.PAUSED || status == RunStatus.WAITING_APPROVAL;
    }

    private AgentRun requireRun(String id) {
        return agentRunStore.get(id).orElseThrow(() -> new NotFoundException("run not found, id=" + id));
    }

    private RunStatus parseStatus(String status) {
        try {
            return RunStatus.valueOf(status);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("invalid run status, status=" + status, "INVALID_RUN_STATUS", e);
        }
    }

    private void requireAccessibleEditableSkills(AgentDefinition source, AgentDefinition executable,
                                                   String callerUserId) {
        if (executable.type != DefinitionType.AGENT
                || !AgentDependencyAccessPolicy.isOwnedEditable(source, callerUserId)
                || executable.publishedConfig != null) return;
        var skillIds = IdLists.clean(executable.skillIds);
        if (!skillIds.isEmpty()) skillService.resolveAccessibleSkills(skillIds, callerUserId);
    }

    private String resolveInputTemplate(AgentDefinition definition) {
        return definition.publishedConfig != null
            ? definition.publishedConfig.inputTemplate
            : definition.inputTemplate;
    }

    public void setManagedRunCancelHandler(Predicate<String> handler) {
        this.managedRunCancelHandler = handler;
    }

    public void setToolApprovalService(ToolApprovalService toolApprovalService) {
        this.toolApprovalService = toolApprovalService;
    }

    public void cancel(String id, String callerUserId) {
        requireReadable(id, callerUserId);
        cancelRun(id);
    }

    // Admin recovery action on the trace page: stops the run behind the trace, including runs triggered
    // by api / schedule / webhook / workflow that have no run UI of their own.
    public void stopByTrace(String traceId, String callerUserId) {
        if (!permissionService.isAdmin(callerUserId)) {
            throw new ForbiddenException("admin required");
        }
        var trace = traceStore.findByTraceId(traceId);
        if (trace == null) {
            throw new NotFoundException("trace not found, traceId=" + traceId);
        }
        var runId = TraceAgentRunLink.runIdOf(trace);
        if (runId == null) {
            throw new BadRequestException("trace has no agent run, traceId=" + traceId, "TRACE_NOT_AGENT_RUN");
        }
        var run = agentRunStore.get(runId).orElseThrow(() -> new NotFoundException("run not found, id=" + runId));
        if (run.traceId != null && !run.traceId.isBlank() && !run.traceId.equals(traceId)) {
            throw new BadRequestException("run does not belong to trace, runId=" + runId, "RUN_TRACE_MISMATCH");
        }
        if (!isCancellable(run.status)) return;
        cancelRun(runId);
    }

    private void cancelRun(String runId) {
        var handler = managedRunCancelHandler;
        if (handler != null && handler.test(runId)) return;
        agentRunner.cancel(runId);
    }

    private void checkRunAccess(AgentRun run, String callerUserId) {
        if (callerUserId == null || callerUserId.equals(run.userId)) return;
        if (permissionService.isApiUser(callerUserId)) {
            if (permissionService.ownsApiUser(callerUserId, run.userId)) return;
            throw new ForbiddenException("run belongs to another user, id=" + run.id);
        }
        if (canReadAgentRuns(callerUserId, run.agentId)) return;
        throw new ForbiddenException("run belongs to another user, id=" + run.id);
    }

    private boolean canReadAgentRuns(String callerUserId, String agentId) {
        if (callerUserId == null) return true;
        if (permissionService.isApiUser(callerUserId)) return false;
        if (permissionService.hasInternalPermission(callerUserId, PermissionCodes.AGENT_MANAGE)) return true;
        var definition = agentDefinitionStore.get(agentId).orElse(null);
        return definition != null && callerUserId.equals(definition.userId);
    }

    private boolean isApiCaller(String callerUserId) {
        return callerUserId != null && permissionService.isApiUser(callerUserId);
    }

    private AgentRunView toView(AgentRun entity, boolean apiCaller) {
        var view = new AgentRunView();
        view.id = entity.id;
        view.agentId = entity.agentId;
        view.triggeredBy = entity.triggeredBy.name();
        view.status = entity.status.name();
        view.input = entity.input;
        view.output = entity.output;
        view.error = entity.error;
        view.errorStack = apiCaller ? null : entity.errorStack;
        view.traceId = entity.traceId;
        view.startedAt = entity.startedAt;
        view.completedAt = entity.completedAt;
        view.tokenUsage = AgentRunViewMapper.tokenUsage(entity);
        AgentRunViewMapper.fillSummary(view, entity);
        return view;
    }

    private AgentRunDetailView toDetailView(AgentRun entity, boolean apiCaller) {
        var view = new AgentRunDetailView();
        view.id = entity.id;
        view.agentId = entity.agentId;
        view.triggeredBy = entity.triggeredBy.name();
        view.status = RunStatusViews.of(entity.status.name());
        view.input = entity.input;
        view.output = entity.output;
        view.error = entity.error;
        view.errorStack = apiCaller ? null : entity.errorStack;
        view.traceId = entity.traceId;
        view.startedAt = entity.startedAt;
        view.completedAt = entity.completedAt;
        view.tokenUsage = AgentRunViewMapper.tokenUsage(entity);
        AgentRunViewMapper.fillDetails(view, entity);
        attachPendingApproval(view, entity);
        if (entity.transcript != null) {
            view.transcript = entity.transcript.stream().map(t -> {
                var entry = new AgentRunDetailView.TranscriptEntryView();
                entry.timestamp = t.timestamp != null ? t.timestamp.toString() : null;
                entry.role = t.role;
                entry.content = t.content;
                entry.name = t.name;
                entry.args = t.args;
                entry.status = t.status;
                entry.result = t.result;
                return entry;
            }).toList();
        }
        if (entity.artifacts != null) {
            view.artifacts = entity.artifacts.stream().map(a -> {
                var artifact = new AgentRunDetailView.ArtifactView();
                artifact.fileId = a.fileId;
                artifact.fileName = a.fileName;
                artifact.contentType = a.contentType;
                artifact.size = a.size;
                artifact.sourcePath = a.sourcePath;
                artifact.title = a.title;
                artifact.description = a.description;
                if (!apiCaller) {
                    var shared = fileService.share(a.fileId, entity.userId);
                    artifact.downloadUrl = publicUrlConfiguration.sharedArtifactDownloadUrl(shared.shareToken);
                }
                artifact.createdAt = a.createdAt;
                return artifact;
            }).toList();
        }
        return view;
    }

    private void attachPendingApproval(AgentRunDetailView view, AgentRun entity) {
        if (entity.status != RunStatus.WAITING_APPROVAL || toolApprovalService == null) return;
        toolApprovalService.findPendingByHost(ApprovalHostType.AGENT_RUN, entity.id).ifPresent(pending ->
                view.pendingApproval = ToolApprovalViewMapper.toPendingView(pending, publicUrlConfiguration, null));
    }
}

