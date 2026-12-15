package ai.core.server.evaluation.service;

import ai.core.server.domain.AgentRun;
import ai.core.server.domain.TranscriptEntry;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.utils.JsonUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Extracts normalized evaluation trajectories and artifact payloads from durable AgentRun records.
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

    public static String artifactsJson(AgentRun run) {
        if (run == null || run.artifacts == null || run.artifacts.isEmpty()) return null;
        return JsonUtil.toJson(run.artifacts);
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
}
