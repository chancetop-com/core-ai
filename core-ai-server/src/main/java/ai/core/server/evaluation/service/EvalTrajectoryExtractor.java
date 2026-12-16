package ai.core.server.evaluation.service;

import ai.core.server.domain.AgentRun;
import ai.core.server.domain.TranscriptEntry;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.utils.JsonUtil;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Extracts normalized evaluation trajectories and artifact payloads from durable AgentRun records,
 * supporting both single-turn extraction and incremental multi-turn merging.
 *
 * @author stephen
 */
public final class EvalTrajectoryExtractor {
    public static EvalBodies.EvalTrajectory fromAgentRun(AgentRun run) {
        if (run == null) return null;
        var hasTraceId = run.traceId != null && !run.traceId.isBlank();
        var hasTranscript = run.transcript != null && !run.transcript.isEmpty();
        if (!hasTraceId && !hasTranscript) return null;

        var trajectory = new EvalBodies.EvalTrajectory();
        trajectory.traceId = hasTraceId ? run.traceId : null;
        trajectory.steps = new ArrayList<>();
        trajectory.toolCalls = new ArrayList<>();
        trajectory.turnCount = extractSteps(run.transcript, trajectory.steps, trajectory.toolCalls);
        return trajectory;
    }

    public static EvalBodies.EvalTrajectory extractTurnDelta(AgentRun run, int userTurnIndex) {
        if (run == null) return null;
        int normalizedTurn = Math.max(0, userTurnIndex);
        var hasTraceId = run.traceId != null && !run.traceId.isBlank();
        var hasTranscript = run.transcript != null && !run.transcript.isEmpty();
        if (!hasTraceId && !hasTranscript) return null;

        var slice = sliceForTurn(run.transcript, normalizedTurn);
        var trajectory = new EvalBodies.EvalTrajectory();
        trajectory.traceId = hasTraceId ? run.traceId : null;
        trajectory.steps = new ArrayList<>(slice.size());
        trajectory.toolCalls = new ArrayList<>();
        boolean hasAgentResponse = false;
        for (int i = 0; i < slice.size(); i++) {
            var entry = slice.get(i);
            if ("assistant".equalsIgnoreCase(entry.role) || "tool_call".equalsIgnoreCase(entry.role)) {
                hasAgentResponse = true;
            }
            trajectory.steps.add(toStep(i, normalizedTurn, entry));
            appendToolCall(entry, normalizedTurn, trajectory.toolCalls);
        }
        trajectory.turnCount = hasAgentResponse ? 1 : 0;
        return trajectory;
    }

    public static EvalBodies.EvalTrajectory mergeTurns(List<TurnSlice> slices) {
        if (slices == null || slices.isEmpty()) return null;
        var merged = new EvalBodies.EvalTrajectory();
        merged.steps = new ArrayList<>();
        merged.toolCalls = new ArrayList<>();
        var agentRunIds = new ArrayList<String>();
        var traceIds = new ArrayList<String>();
        var respondingTurns = new LinkedHashSet<Integer>();

        for (var slice : slices) {
            if (slice == null) continue;
            if (slice.agentRunId() != null && !slice.agentRunId().isBlank()) {
                agentRunIds.add(slice.agentRunId());
            }
            var traceId = firstNonBlank(slice.traceId(), slice.delta() == null ? null : slice.delta().traceId);
            if (traceId != null) {
                traceIds.add(traceId);
                if (merged.traceId == null) {
                    merged.traceId = traceId;
                }
            }
            if (slice.delta() == null) continue;
            appendMergedSteps(slice, merged.steps, respondingTurns);
            appendMergedToolCalls(slice, merged.toolCalls);
        }

        merged.turnCount = respondingTurns.size();
        merged.agentRunIds = agentRunIds.isEmpty() ? null : agentRunIds;
        merged.traceIds = traceIds.isEmpty() ? null : traceIds;
        return merged;
    }

    public static String artifactsJson(AgentRun run) {
        if (run == null || run.artifacts == null || run.artifacts.isEmpty()) return null;
        return JsonUtil.toJson(run.artifacts);
    }

    private static List<TranscriptEntry> sliceForTurn(List<TranscriptEntry> transcript, int userTurnIndex) {
        if (transcript == null || transcript.isEmpty()) return List.of();
        if (userTurnIndex == 0) return transcript;
        int lastUserIdx = -1;
        for (int i = transcript.size() - 1; i >= 0; i--) {
            var entry = transcript.get(i);
            if (entry != null && "user".equalsIgnoreCase(entry.role)) {
                lastUserIdx = i;
                break;
            }
        }
        if (lastUserIdx < 0) return List.of();
        return transcript.subList(lastUserIdx, transcript.size());
    }

    private static void appendMergedSteps(TurnSlice slice, List<EvalBodies.TrajectoryStep> target,
                                          Set<Integer> respondingTurns) {
        if (slice.delta().steps == null) return;
        for (var step : slice.delta().steps) {
            if (step == null) continue;
            var copy = copyStep(step, target.size(), step.turnIndex != null ? step.turnIndex : slice.userTurnIndex());
            if ("assistant".equalsIgnoreCase(copy.role) || "tool_call".equalsIgnoreCase(copy.role)) {
                respondingTurns.add(copy.turnIndex);
            }
            target.add(copy);
        }
    }

    private static void appendMergedToolCalls(TurnSlice slice, List<EvalBodies.ToolCallRecord> target) {
        if (slice.delta().toolCalls == null) return;
        for (var call : slice.delta().toolCalls) {
            if (call == null) continue;
            var copy = copyToolCall(call, target.size(), call.turnIndex != null ? call.turnIndex : slice.userTurnIndex());
            target.add(copy);
        }
    }

    private static EvalBodies.TrajectoryStep copyStep(EvalBodies.TrajectoryStep source, int stepIndex, int turnIndex) {
        var copy = new EvalBodies.TrajectoryStep();
        copy.stepIndex = stepIndex;
        copy.turnIndex = turnIndex;
        copy.timestamp = source.timestamp;
        copy.role = source.role;
        copy.content = source.content;
        copy.toolName = source.toolName;
        copy.toolArgsJson = source.toolArgsJson;
        copy.toolStatus = source.toolStatus;
        copy.toolResult = source.toolResult;
        return copy;
    }

    private static EvalBodies.ToolCallRecord copyToolCall(EvalBodies.ToolCallRecord source, int sequenceIndex, int turnIndex) {
        var copy = new EvalBodies.ToolCallRecord();
        copy.sequenceIndex = sequenceIndex;
        copy.turnIndex = turnIndex;
        copy.toolName = source.toolName;
        copy.argsJson = source.argsJson;
        copy.status = source.status;
        copy.result = source.result;
        return copy;
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) return first;
        if (second != null && !second.isBlank()) return second;
        return null;
    }

    private static int extractSteps(List<TranscriptEntry> transcript,
                                    List<EvalBodies.TrajectoryStep> steps,
                                    List<EvalBodies.ToolCallRecord> toolCalls) {
        if (transcript == null || transcript.isEmpty()) return 0;
        int turnIndex = 0;
        int turnCount = 0;
        boolean inAssistantTurn = false;
        for (int i = 0; i < transcript.size(); i++) {
            var entry = transcript.get(i);
            if (i > 0 && "user".equalsIgnoreCase(entry.role)) {
                turnIndex++;
                inAssistantTurn = false;
            }
            if ("assistant".equalsIgnoreCase(entry.role) || "tool_call".equalsIgnoreCase(entry.role)) {
                if (!inAssistantTurn) {
                    turnCount++;
                    inAssistantTurn = true;
                }
            } else if (!"tool".equalsIgnoreCase(entry.role)) {
                inAssistantTurn = false;
            }
            steps.add(toStep(i, turnIndex, entry));
            appendToolCall(entry, turnIndex, toolCalls);
        }
        return turnCount;
    }

    private static EvalBodies.TrajectoryStep toStep(int stepIndex, int turnIndex, TranscriptEntry entry) {
        var step = new EvalBodies.TrajectoryStep();
        step.stepIndex = stepIndex;
        step.turnIndex = turnIndex;
        step.timestamp = entry.timestamp == null ? null : entry.timestamp.toString();
        step.role = entry.role;
        step.content = entry.content;
        step.toolName = entry.name;
        step.toolArgsJson = entry.args;
        step.toolStatus = entry.status;
        step.toolResult = entry.result;
        return step;
    }

    private static void appendToolCall(TranscriptEntry entry, int turnIndex, List<EvalBodies.ToolCallRecord> toolCalls) {
        if ("tool_call".equalsIgnoreCase(entry.role) || entry.name != null && entry.args != null) {
            var record = new EvalBodies.ToolCallRecord();
            record.sequenceIndex = toolCalls.size();
            record.turnIndex = turnIndex;
            record.toolName = entry.name;
            record.argsJson = entry.args;
            record.status = entry.status;
            record.result = entry.result;
            toolCalls.add(record);
            return;
        }
        if ("tool".equalsIgnoreCase(entry.role)) {
            var resultText = entry.result != null ? entry.result : entry.content;
            var status = entry.status != null ? entry.status : "COMPLETED";
            var pending = findPendingCall(toolCalls, entry.name);
            if (pending != null) {
                pending.result = resultText;
                pending.status = status;
                return;
            }
            var record = new EvalBodies.ToolCallRecord();
            record.sequenceIndex = toolCalls.size();
            record.turnIndex = turnIndex;
            record.toolName = entry.name;
            record.status = status;
            record.result = resultText;
            toolCalls.add(record);
        }
    }

    private static EvalBodies.ToolCallRecord findPendingCall(List<EvalBodies.ToolCallRecord> toolCalls, String toolName) {
        for (var call : toolCalls) {
            if (call.result != null) continue;
            if (toolName == null || Objects.equals(call.toolName, toolName)) return call;
        }
        return null;
    }

    private EvalTrajectoryExtractor() {
    }

    public record TurnSlice(int userTurnIndex, String agentRunId, String traceId, EvalBodies.EvalTrajectory delta) {
    }
}
