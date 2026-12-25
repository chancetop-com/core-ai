package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.CancelReason;
import ai.core.agent.MaxTurnsExceededException;
import ai.core.agent.NodeStatus;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.sandbox.Sandbox;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.approval.ToolApprovalStore;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.TokenUsage;
import ai.core.server.domain.TranscriptEntry;
import ai.core.server.domain.TriggerType;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.sandboxhub.RunAgentRegistry;
import ai.core.tool.approval.AgentPauseState;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Synchronous single-run execution kernel shared by durable async workers. Allocates sandboxes
 * lazily only when execution starts and returns structured terminal outcomes without mutating
 * worker leases or queue state.
 *
 * @author xander
 */
public class AgentRunExecutionCore {
    private static final Logger LOGGER = LoggerFactory.getLogger(AgentRunExecutionCore.class);
    private static final int OWNERSHIP_RENEW_SECONDS = 30;
    private static final String CODE_MAX_TURNS = "MAX_TURNS_EXCEEDED";
    private static final String CODE_TIMED_OUT = "DEADLINE_EXCEEDED";
    private static final String CODE_CANCELLED = "CANCELLED";
    private static final String CODE_EXECUTION_FAILED = "EXECUTION_FAILED";

    private static Throwable unwrapCause(Throwable error) {
        Throwable cause = error.getCause();
        return cause != null ? cause : error;
    }

    private static boolean isTimeoutException(Throwable error) {
        Throwable cursor = error;
        while (cursor != null) {
            if (cursor instanceof HttpTimeoutException
                    || cursor instanceof SocketTimeoutException
                    || cursor instanceof TimeoutException) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    static TokenUsage tokenUsage(Agent agent) {
        if (agent == null || agent.getCurrentTokenUsage() == null) return null;
        var usage = agent.getCurrentTokenUsage();
        var tokenUsage = new TokenUsage();
        tokenUsage.input = (long) usage.getPromptTokens();
        tokenUsage.output = (long) usage.getCompletionTokens();
        var details = usage.getPromptTokensDetails();
        tokenUsage.cached = details == null ? 0L : (long) details.cachedTokens;
        return tokenUsage;
    }

    private static TokenUsage tokenUsage(long input, long output) {
        var tokenUsage = new TokenUsage();
        tokenUsage.input = input;
        tokenUsage.output = output;
        return tokenUsage;
    }

    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
    private final Map<String, Agent> activeAgents = new ConcurrentHashMap<>();
    private RunSandboxReleaseScheduler sandboxReleases;

    @Inject
    SandboxService sandboxService;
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

    public ExecutionOutcome execute(ExecutionRequest request) {
        var runEntity = request.runEntity();
        var definition = request.definition();
        var timeoutSeconds = request.timeoutSeconds() != null && request.timeoutSeconds() > 0
                ? request.timeoutSeconds()
                : RunTimeouts.seconds(definition);
        if (request.cancelCheck().getAsBoolean()) {
            return ExecutionOutcome.cancelled(null, null, runEntity.traceId);
        }
        if (definition.type == DefinitionType.LLM_CALL) {
            return executeLlmCall(runEntity, definition, request.attachments(), timeoutSeconds, request.cancelCheck());
        }
        return executeAgent(request, timeoutSeconds);
    }

    public boolean cancelLocal(String runId, CancelReason reason) {
        var agent = activeAgents.get(runId);
        if (agent == null) return false;
        agent.cancel(reason != null ? reason : CancelReason.USER_CANCELLED);
        return true;
    }

    public void shutdown() {
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(15, TimeUnit.SECONDS)) {
                scheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            scheduler.shutdownNow();
        }
    }

    private ExecutionOutcome executeLlmCall(AgentRun runEntity, AgentDefinition definition,
                                            List<LLMCallRequest.Attachment> attachments, int timeoutSeconds,
                                            BooleanSupplier cancelCheck) {
        try {
            var result = tracer.runLLMCallWithTrace(runEntity, definition, null, llmCallExecutor, attachments, timeoutSeconds);
            var config = definition.publishedConfig;
            var systemPrompt = config != null && config.systemPromptId != null ? null : "llm_call";
            var transcript = builder.buildLLMCallTranscript(systemPrompt, runEntity.input, result.output());
            var usage = tokenUsage(result.inputTokens(), result.outputTokens());
            if (cancelCheck.getAsBoolean()) {
                return ExecutionOutcome.cancelled(usage, transcript, runEntity.traceId);
            }
            builder.extractDatasetRecords(result.output(), definition, runEntity.id, runEntity.agentId, runEntity.startedAt);
            return ExecutionOutcome.succeeded(result.output(), usage, transcript, runEntity.traceId);
        } catch (Exception e) {
            if (cancelCheck.getAsBoolean()) {
                return ExecutionOutcome.cancelled(null, null, runEntity.traceId);
            }
            if (isTimeoutException(e)) {
                return ExecutionOutcome.timedOut("execution timed out after " + timeoutSeconds + "s", null, null, runEntity.traceId);
            }
            LOGGER.error("async llm run failed, runId={}", runEntity.id, e);
            return ExecutionOutcome.failed(CODE_EXECUTION_FAILED, AgentRunErrors.message(e),
                    AgentRunErrors.stackTrace(e), null, null, runEntity.traceId);
        }
    }

    private ExecutionOutcome executeAgent(ExecutionRequest request, int timeoutSeconds) {
        var runEntity = request.runEntity();
        var definition = request.definition();
        var cancelCheck = request.cancelCheck();
        Sandbox sandbox = null;
        Agent agent = null;
        ScheduledFuture<?> ownershipLease = null;
        ScheduledFuture<?> timeoutFuture = null;
        var timedOut = new AtomicBoolean(false);
        try {
            var sandboxConfig = sandboxService.getEffectiveConfig(definition);
            sandbox = sandboxService.createSandbox(sandboxConfig, runEntity.id, definition.userId);
            agent = builder.buildAgent(runEntity, definition, sandbox, Map.of(), request.attachments());
            activeAgents.put(runEntity.id, agent);
            if (cancelCheck.getAsBoolean()) {
                return ExecutionOutcome.cancelled(null, null, runEntity.traceId);
            }
            ownershipLease = publishRunAgent(runEntity.id, agent, sandbox);
            var targetAgent = agent;
            timeoutFuture = scheduler.schedule(() -> {
                timedOut.set(true);
                targetAgent.cancel(CancelReason.TIMEOUT);
            }, timeoutSeconds, TimeUnit.SECONDS);
            var output = tracer.runAgentWithTrace(runEntity, definition, agent, null);
            return completedAgentOutcome(request, agent, output, timeoutSeconds, timedOut.get());
        } catch (Exception e) {
            return failedAgentOutcome(request, agent, e, timeoutSeconds, timedOut.get());
        } finally {
            activeAgents.remove(runEntity.id);
            if (timeoutFuture != null) timeoutFuture.cancel(false);
            if (ownershipLease != null) ownershipLease.cancel(false);
            if (agent != null) {
                if (runAgents != null) runAgents.unregister(runEntity.id);
                if (ownershipRegistry != null) ownershipRegistry.release(runEntity.id);
            }
            if (sandbox != null) {
                var trigger = runEntity.triggeredBy != null ? runEntity.triggeredBy : TriggerType.API;
                sandboxReleases().schedule(runEntity.id, trigger);
            }
        }
    }

    public ExecutionOutcome resume(ResumeRequest request) {
        var runEntity = request.runEntity();
        var definition = request.definition();
        var cp = request.checkpoint();
        var cancelCheck = request.cancelCheck();
        int configured = request.timeoutSeconds() != null && request.timeoutSeconds() > 0
                ? request.timeoutSeconds() : RunTimeouts.seconds(definition);
        long elapsedSec = cp.activeElapsedMs != null ? Math.max(0L, cp.activeElapsedMs / 1000L) : 0L;
        int timeoutSeconds = (int) Math.max(30L, configured - elapsedSec);
        Sandbox sandbox = null;
        Agent agent = null;
        ScheduledFuture<?> ownershipLease = null;
        ScheduledFuture<?> timeoutFuture = null;
        var timedOut = new AtomicBoolean(false);
        try {
            var sandboxConfig = sandboxService.getEffectiveConfig(definition);
            sandbox = sandboxService.createSandbox(sandboxConfig, runEntity.id, definition.userId);
            var snapshot = AgentRunApprovalCheckpointCodec.decodeHarness(cp);
            var variables = AgentRunApprovalCheckpointCodec.decodeVariables(cp);
            agent = AgentRunResumeBuilder.buildForResume(builder, new AgentRunResumeBuilder.ResumeBuildParams(
                    runEntity, definition, sandbox, variables, request.attachments(), cp, snapshot));
            activeAgents.put(runEntity.id, agent);
            if (cancelCheck.getAsBoolean()) {
                return ExecutionOutcome.cancelled(null, null, runEntity.traceId);
            }
            ownershipLease = publishRunAgent(runEntity.id, agent, sandbox);
            var targetAgent = agent;
            timeoutFuture = scheduler.schedule(() -> {
                timedOut.set(true);
                targetAgent.cancel(CancelReason.TIMEOUT);
            }, timeoutSeconds, TimeUnit.SECONDS);
            var resumeInput = AgentRunApprovalCheckpointCodec.buildResumeInput(cp, request.approval(), agent, request.approvalStore());
            var output = tracer.resumeAgentWithTrace(runEntity, definition, agent, resumeInput, cp.parentTraceId, cp.parentSpanId);
            var execReq = new ExecutionRequest(runEntity, definition, request.attachments(), timeoutSeconds, cancelCheck);
            return completedAgentOutcome(execReq, agent, output, timeoutSeconds, timedOut.get());
        } catch (Exception e) {
            var execReq = new ExecutionRequest(runEntity, definition, request.attachments(), timeoutSeconds, cancelCheck);
            return failedAgentOutcome(execReq, agent, e, timeoutSeconds, timedOut.get());
        } finally {
            cleanupAgentExecution(runEntity, agent, sandbox, timeoutFuture, ownershipLease);
        }
    }

    private void cleanupAgentExecution(AgentRun runEntity, Agent agent, Sandbox sandbox,
                                       ScheduledFuture<?> timeoutFuture, ScheduledFuture<?> ownershipLease) {
        activeAgents.remove(runEntity.id);
        if (timeoutFuture != null) timeoutFuture.cancel(false);
        if (ownershipLease != null) ownershipLease.cancel(false);
        if (agent != null) {
            if (runAgents != null) runAgents.unregister(runEntity.id);
            if (ownershipRegistry != null) ownershipRegistry.release(runEntity.id);
        }
        if (sandbox != null) {
            var trigger = runEntity.triggeredBy != null ? runEntity.triggeredBy : TriggerType.API;
            sandboxReleases().schedule(runEntity.id, trigger);
        }
    }

    private ExecutionOutcome completedAgentOutcome(ExecutionRequest request, Agent agent, String output,
                                                   int timeoutSeconds, boolean timedOut) {
        var runEntity = request.runEntity();
        var usage = tokenUsage(agent);
        if (agent.getNodeStatus() == NodeStatus.WAITING_FOR_USER_APPROVAL) {
            var pauseState = agent.getExecutionContext() != null ? agent.getExecutionContext().getPauseState() : null;
            var spanIds = AgentRunTracer.currentSpanIds();
            var capture = new PauseCapture(pauseState, AgentRunApprovalCheckpointCodec.serializeAgent(agent),
                    spanIds[0], spanIds[1], agent.getCurrentCostUsd(), agent);
            return ExecutionOutcome.waitingApproval(usage, builder.buildTranscript(agent), runEntity.traceId, capture);
        }
        var transcript = builder.buildTranscript(agent);
        if (timedOut || isTimedOutCancellation(agent)) {
            return ExecutionOutcome.timedOut("execution timed out after " + timeoutSeconds + "s", usage, transcript, runEntity.traceId);
        }
        if (isCancelled(agent, request.cancelCheck())) {
            return ExecutionOutcome.cancelled(usage, transcript, runEntity.traceId);
        }
        builder.extractDatasetRecords(output, request.definition(), runEntity.id, runEntity.agentId, runEntity.startedAt);
        return ExecutionOutcome.succeeded(output, usage, transcript, runEntity.traceId);
    }

    private ExecutionOutcome failedAgentOutcome(ExecutionRequest request, Agent agent, Exception error,
                                                int timeoutSeconds, boolean timedOut) {
        var runEntity = request.runEntity();
        var usage = tokenUsage(agent);
        var transcript = agent != null ? builder.buildTranscript(agent) : null;
        if (unwrapCause(error) instanceof MaxTurnsExceededException maxTurnsEx) {
            return ExecutionOutcome.failed(CODE_MAX_TURNS, "max turns reached: " + maxTurnsEx.maxTurns,
                    AgentRunErrors.stackTrace(error), usage, transcript, runEntity.traceId);
        }
        if (timedOut || isTimedOutCancellation(agent)) {
            return ExecutionOutcome.timedOut("execution timed out after " + timeoutSeconds + "s", usage, transcript, runEntity.traceId);
        }
        if (isCancelled(agent, request.cancelCheck())) {
            return ExecutionOutcome.cancelled(usage, transcript, runEntity.traceId);
        }
        LOGGER.error("async agent run failed, runId={}", runEntity.id, error);
        return ExecutionOutcome.failed(CODE_EXECUTION_FAILED, AgentRunErrors.message(error),
                AgentRunErrors.stackTrace(error), usage, transcript, runEntity.traceId);
    }

    private boolean isCancelled(Agent agent, BooleanSupplier cancelCheck) {
        return agent != null && agent.isCancelled() || cancelCheck.getAsBoolean();
    }

    private boolean isTimedOutCancellation(Agent agent) {
        return agent != null
                && agent.isCancelled()
                && agent.getCancellationToken() != null
                && agent.getCancellationToken().getReason() == CancelReason.TIMEOUT;
    }

    private ScheduledFuture<?> publishRunAgent(String runId, Agent agent, Sandbox sandbox) {
        if (sandbox == null || runAgents == null) return null;
        runAgents.register(runId, agent);
        if (ownershipRegistry == null) return null;
        if (!ownershipRegistry.claimOrRenew(runId)) {
            LOGGER.warn("failed to claim run ownership, sandbox hub calls for it may fail, runId={}", runId);
            return null;
        }
        return scheduler.scheduleAtFixedRate(() -> ownershipRegistry.renew(runId),
                OWNERSHIP_RENEW_SECONDS, OWNERSHIP_RENEW_SECONDS, TimeUnit.SECONDS);
    }

    private RunSandboxReleaseScheduler sandboxReleases() {
        if (sandboxReleases == null) sandboxReleases = new RunSandboxReleaseScheduler(sandboxService, scheduler);
        return sandboxReleases;
    }

    public enum Status {
        SUCCEEDED,
        WAITING_APPROVAL,
        FAILED,
        TIMED_OUT,
        CANCELLED
    }

    public record ExecutionRequest(AgentRun runEntity, AgentDefinition definition,
                                   List<LLMCallRequest.Attachment> attachments, Integer timeoutSeconds,
                                   BooleanSupplier cancelCheck) {
    }

    public record ResumeRequest(AgentRun runEntity, AgentDefinition definition,
                                List<LLMCallRequest.Attachment> attachments, Integer timeoutSeconds,
                                ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval,
                                ToolApprovalStore approvalStore, BooleanSupplier cancelCheck) {
    }

    public record PauseCapture(AgentPauseState pauseState, String agentPersistenceJson,
                               String parentTraceId, String parentSpanId, double costUsd, Agent agent) {
    }

    public record ExecutionOutcome(Status status, String output, String errorCode, String errorMessage,
                                   boolean retryable, String errorStack, TokenUsage tokenUsage,
                                   List<TranscriptEntry> transcript, String traceId, PauseCapture pauseCapture) {
        public static ExecutionOutcome succeeded(String output, TokenUsage tokenUsage,
                                                 List<TranscriptEntry> transcript, String traceId) {
            return new ExecutionOutcome(Status.SUCCEEDED, output, null, null, false, null, tokenUsage, transcript, traceId, null);
        }

        public static ExecutionOutcome waitingApproval(TokenUsage tokenUsage, List<TranscriptEntry> transcript,
                                                       String traceId, PauseCapture pauseCapture) {
            return new ExecutionOutcome(Status.WAITING_APPROVAL, null, null, null, false, null, tokenUsage, transcript, traceId, pauseCapture);
        }

        public static ExecutionOutcome failed(String errorCode, String errorMessage, String errorStack,
                                              TokenUsage tokenUsage, List<TranscriptEntry> transcript, String traceId) {
            return new ExecutionOutcome(Status.FAILED, null, errorCode, errorMessage, false, errorStack, tokenUsage, transcript, traceId, null);
        }

        public static ExecutionOutcome timedOut(String message, TokenUsage tokenUsage,
                                                List<TranscriptEntry> transcript, String traceId) {
            return new ExecutionOutcome(Status.TIMED_OUT, null, CODE_TIMED_OUT, message, true, null, tokenUsage, transcript, traceId, null);
        }

        public static ExecutionOutcome cancelled(TokenUsage tokenUsage, List<TranscriptEntry> transcript, String traceId) {
            return new ExecutionOutcome(Status.CANCELLED, null, CODE_CANCELLED, "execution cancelled", false, null, tokenUsage, transcript, traceId, null);
        }
    }
}
