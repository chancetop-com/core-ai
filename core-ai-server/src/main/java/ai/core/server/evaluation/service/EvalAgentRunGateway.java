package ai.core.server.evaluation.service;

import ai.core.agent.ExecutionContext;
import ai.core.prompt.SystemVariables;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TriggerType;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.run.AgentRunStore;
import ai.core.server.run.AgentRunner;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Executes a frozen candidate through the native Agent runtime and polls its durable run record
 * without blocking evaluation worker threads.
 *
 * @author stephen
 */
public class EvalAgentRunGateway {
    private static final Logger LOGGER = LoggerFactory.getLogger(EvalAgentRunGateway.class);

    @Inject
    AgentRunner agentRunner;
    @Inject
    AgentRunStore agentRunStore;
    @Inject
    EvalSnapshotBuilder snapshotBuilder;

    public String start(EvalBodies.CandidateSnapshotBody snapshot, String actorId, String input,
                        Map<String, String> variables, int maxTurns, int timeoutSeconds) {
        return start(new DispatchRequest(snapshot, actorId, input, variables, null, null, null, maxTurns, timeoutSeconds));
    }

    public String start(DispatchRequest request) {
        var definition = snapshotBuilder.detachedDefinition(
            request.snapshot(), request.actorId(), request.maxTurns(), request.timeoutSeconds());
        var merged = mergeVariables(request.variables(), request.evaluationClock(),
            request.mockConfigJson(), request.conversationHistoryJson());
        return agentRunner.runAs(definition, request.input(), TriggerType.MANUAL, request.actorId(), merged);
    }

    public Optional<Outcome> poll(String agentRunId) {
        var run = agentRunStore.get(agentRunId).orElse(null);
        if (run == null) {
            return Optional.of(new Outcome(EvalEnums.ExecutionResult.PLATFORM_ERROR, null, null, null, null,
                "agent run record disappeared"));
        }
        if (!terminal(run.status)) return Optional.empty();
        return Optional.of(toOutcome(run));
    }

    public Optional<Outcome> poll(String agentRunId, int userTurnIndex) {
        if (userTurnIndex <= 0 || agentRunStore == null) {
            return poll(agentRunId);
        }
        var run = agentRunStore.get(agentRunId).orElse(null);
        if (run == null) {
            return Optional.of(new Outcome(EvalEnums.ExecutionResult.PLATFORM_ERROR, null, null, null, null,
                "agent run record disappeared"));
        }
        if (!terminal(run.status)) return Optional.empty();
        return Optional.of(toOutcome(run, userTurnIndex));
    }

    public void cancel(String agentRunId) {
        if (agentRunId == null) return;
        try {
            agentRunner.cancel(agentRunId);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to cancel agent run for evaluation, agentRunId={}", agentRunId, e);
        }
    }

    Map<String, String> mergeVariables(Map<String, String> variables, String evaluationClock) {
        return mergeVariables(variables, evaluationClock, null, null);
    }

    Map<String, String> mergeVariables(Map<String, String> variables, String evaluationClock, String mockConfigJson) {
        return mergeVariables(variables, evaluationClock, mockConfigJson, null);
    }

    Map<String, String> mergeVariables(Map<String, String> variables, String evaluationClock,
                                       String mockConfigJson, String conversationHistoryJson) {
        var merged = new HashMap<String, String>();
        if (variables != null) {
            for (var entry : variables.entrySet()) {
                var key = entry.getKey();
                if (key == null || key.startsWith(ExecutionContext.INTERNAL_VARIABLE_PREFIX)) continue;
                merged.put(key, entry.getValue());
            }
        }
        if (evaluationClock != null && !evaluationClock.isBlank()) {
            merged.put(SystemVariables.EVALUATION_CLOCK_KEY, evaluationClock);
        }
        if (mockConfigJson != null && !mockConfigJson.isBlank()) {
            merged.put(EvalMockToolProvider.MOCK_CONFIG_VARIABLE, mockConfigJson);
        }
        if (conversationHistoryJson != null && !conversationHistoryJson.isBlank()) {
            merged.put(EvalConversationHistory.HISTORY_VARIABLE, conversationHistoryJson);
        }
        merged.put("__eval_mode", "true");
        return merged;
    }

    private boolean terminal(RunStatus status) {
        return status == RunStatus.COMPLETED || status == RunStatus.FAILED || status == RunStatus.TIMEOUT
            || status == RunStatus.CANCELLED || status == RunStatus.REJECTED;
    }

    Outcome toOutcome(AgentRun run) {
        return toOutcome(run, -1);
    }

    Outcome toOutcome(AgentRun run, int userTurnIndex) {
        var usage = new EvalBodies.TrialUsage();
        if (run.tokenUsage != null) {
            usage.inputTokens = toInt(run.tokenUsage.input);
            usage.outputTokens = toInt(run.tokenUsage.output);
        }
        var usageJson = usage.inputTokens == null && usage.outputTokens == null ? null : JsonUtil.toJson(usage);
        var trajectory = userTurnIndex < 0
            ? EvalTrajectoryExtractor.fromAgentRun(run)
            : EvalTrajectoryExtractor.extractTurnDelta(run, userTurnIndex);
        var traceJson = trajectory == null ? null : JsonUtil.toJson(trajectory);
        var artifactsJson = EvalTrajectoryExtractor.artifactsJson(run);
        var error = run.error;
        if (run.status == RunStatus.COMPLETED) {
            if (error != null && error.startsWith("max turns reached")) {
                return new Outcome(EvalEnums.ExecutionResult.AGENT_FAILED, run.output, traceJson, artifactsJson, usageJson, error);
            }
            return new Outcome(EvalEnums.ExecutionResult.SUCCEEDED, run.output, traceJson, artifactsJson, usageJson, null);
        }
        if (run.status == RunStatus.TIMEOUT) {
            return new Outcome(EvalEnums.ExecutionResult.TIMEOUT, null, traceJson, artifactsJson, usageJson, error);
        }
        if (run.status == RunStatus.CANCELLED) {
            return new Outcome(EvalEnums.ExecutionResult.CANCELLED, null, traceJson, artifactsJson, usageJson, error);
        }
        if (run.status == RunStatus.REJECTED) {
            return new Outcome(EvalEnums.ExecutionResult.PLATFORM_ERROR, null, traceJson, artifactsJson, usageJson, error);
        }
        if (error != null && error.contains("CancellationException")) {
            return new Outcome(EvalEnums.ExecutionResult.CANCELLED, null, traceJson, artifactsJson, usageJson, error);
        }
        return new Outcome(EvalEnums.ExecutionResult.AGENT_FAILED, null, traceJson, artifactsJson, usageJson, error);
    }

    private Integer toInt(Long value) {
        if (value == null) return null;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, value));
    }

    public record DispatchRequest(EvalBodies.CandidateSnapshotBody snapshot, String actorId, String input,
                                  Map<String, String> variables, String evaluationClock, String mockConfigJson,
                                  String conversationHistoryJson, int maxTurns, int timeoutSeconds) {
    }

    public record Outcome(EvalEnums.ExecutionResult result, String output, String traceJson, String artifactsJson,
                          String usageJson, String error) {
    }
}
