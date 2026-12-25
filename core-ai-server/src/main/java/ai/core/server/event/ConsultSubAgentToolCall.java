package ai.core.server.event;

import ai.core.agent.CancelReason;
import ai.core.agent.CancellationException;
import ai.core.agent.CancellationToken;
import ai.core.agent.ExecutionContext;
import ai.core.agent.NodeStatus;
import ai.core.server.agent.SubAgentAssembler;
import ai.core.server.domain.AgentDefinition;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameter;
import ai.core.tool.ToolCallParameterType;
import ai.core.tool.ToolCallResult;
import ai.core.tool.async.AsyncToolTaskExecutor;
import io.opentelemetry.context.Context;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Synchronous read-only consultation tool generated for subagents mounted in dispatch mode. Answers
 * from an isolated fork of the target agent without touching any running dispatched job.
 *
 * @author stephen
 */
public final class ConsultSubAgentToolCall extends ToolCall {
    private static final String QUERY_PARAM = "query";

    public static ConsultSubAgentToolCall create(String toolName,
                                                 AgentDefinition targetDefinition,
                                                 String ownerUserId,
                                                 ForkConsultationService consultationService) {
        var tool = new ConsultSubAgentToolCall(targetDefinition, ownerUserId, consultationService);
        tool.setName(toolName);
        tool.setDescription(buildDescription(targetDefinition, SubAgentAssembler.dispatchToolName(toolName)));
        tool.setParameters(List.of(ToolCallParameter.builder()
                .name(QUERY_PARAM)
                .description("The question to ask the agent about its rules or current state.")
                .type(ToolCallParameterType.STRING)
                .required(Boolean.TRUE)
                .build()));
        return tool;
    }

    private static String buildDescription(AgentDefinition target, String dispatchToolName) {
        var name = target.name != null && !target.name.isBlank() ? target.name : target.id;
        var base = "Read-only consultation with " + name + " via an isolated fork: returns its answer synchronously in this turn "
                + "without interrupting, injecting into, or changing any job it is already running; it sees your session context "
                + "and the current state of jobs dispatched to it. Use " + dispatchToolName + " instead when you want it to do work asynchronously.";
        if (target.description != null && !target.description.isBlank()) {
            return base + " Agent description: " + target.description;
        }
        return base;
    }

    private final AgentDefinition targetDefinition;
    private final String ownerUserId;
    private final ForkConsultationService consultationService;

    private ConsultSubAgentToolCall(AgentDefinition targetDefinition,
                                    String ownerUserId,
                                    ForkConsultationService consultationService) {
        this.targetDefinition = targetDefinition;
        this.ownerUserId = ownerUserId;
        this.consultationService = consultationService;
    }

    @Override
    public ToolCallResult execute(String arguments) {
        return ToolCallResult.failed("consultation tool requires a session execution context");
    }

    @Override
    public ToolCallResult execute(String arguments, ExecutionContext context) {
        if (consultationService == null) {
            return ToolCallResult.hardFailed("fork consultation service is not configured");
        }
        if (context == null || context.getSessionId() == null || context.getSessionId().isBlank()
                || context.getSessionId().startsWith("run:") || context.isSubagent()) {
            return ToolCallResult.failed("consultation tool can only be invoked from a top-level session");
        }
        var args = parseArguments(arguments);
        var query = getStringValue(args, QUERY_PARAM);
        if (query == null || query.isBlank()) {
            return ToolCallResult.failed("missing required parameter: query");
        }
        var effectiveOwner = ownerUserId != null && !ownerUserId.isBlank() ? ownerUserId : context.getUserId();
        ForkConsultationService.PreparedConsultation prepared;
        try {
            prepared = consultationService.prepare(targetDefinition, context.getSessionId(), effectiveOwner, query, context);
        } catch (RuntimeException e) {
            return ToolCallResult.failed("failed to prepare consultation with '" + getName() + "': " + e.getMessage(), e)
                    .withToolName(getName());
        }
        return runAndAwait(prepared, context);
    }

    private ToolCallResult runAndAwait(ForkConsultationService.PreparedConsultation prepared, ExecutionContext parentContext) {
        var executor = AsyncToolTaskExecutor.getInstance().getExecutor();
        var otelContext = Context.current();
        var future = CompletableFuture.supplyAsync(() -> {
            try (var _ = otelContext.makeCurrent()) {
                return prepared.agent().run(prepared.prompt(), prepared.context());
            }
        }, executor);
        var childToken = prepared.cancellationToken();
        var timeoutMs = resolveTimeoutMs(parentContext);
        try {
            var result = childToken != null
                    ? childToken.orCancel(future, timeoutMs)
                    : future.get(timeoutMs, TimeUnit.MILLISECONDS);
            if (prepared.agent().getNodeStatus() == NodeStatus.FAILED) {
                return ToolCallResult.failed("consultation with '" + getName() + "' failed: " + result).withToolName(getName());
            }
            return ToolCallResult.completed(result)
                    .withToolName(getName())
                    .withStats("subagent_id", targetDefinition.id)
                    .withStats("subagent_name", getName())
                    .withStats("subagent_status", prepared.agent().getNodeStatus().name());
        } catch (CancellationException e) {
            future.cancel(true);
            cancelFork(childToken);
            return cancelledResult(prepared);
        } catch (TimeoutException e) {
            future.cancel(true);
            if (childToken != null) childToken.cancel(CancelReason.TIMEOUT);
            return cancelledResult(prepared);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            cancelFork(childToken);
            return cancelledResult(prepared);
        } catch (ExecutionException e) {
            var cause = e.getCause() != null ? e.getCause() : e;
            return ToolCallResult.failed("consultation with '" + getName() + "' error: " + cause.getMessage(), cause)
                    .withToolName(getName());
        } finally {
            if (childToken != null) childToken.disconnect();
        }
    }

    private ToolCallResult cancelledResult(ForkConsultationService.PreparedConsultation prepared) {
        var partial = prepared.agent().getOutput();
        if (partial != null && !partial.isBlank()) {
            return ToolCallResult.completed(partial)
                    .withToolName(getName())
                    .withStats("subagent_id", targetDefinition.id)
                    .withStats("consultation_fork", "cancelled_with_partial_result");
        }
        return ToolCallResult.failed("consultation with '" + getName() + "' cancelled or timed out").withToolName(getName());
    }

    private void cancelFork(CancellationToken childToken) {
        if (childToken != null) childToken.cancel(CancelReason.USER_CANCELLED);
    }

    private long resolveTimeoutMs(ExecutionContext context) {
        long timeoutMs = getTimeoutMs();
        var budget = context.getRunBudget();
        if (budget != null && budget.time() != null) {
            long remaining = budget.time().remainingMillis() - budget.time().reserveMillis();
            timeoutMs = Math.min(timeoutMs, Math.max(1, remaining));
        }
        return timeoutMs;
    }

    @Override
    public boolean isSubAgent() {
        return true;
    }
}
