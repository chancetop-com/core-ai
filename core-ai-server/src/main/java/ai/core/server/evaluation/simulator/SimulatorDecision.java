package ai.core.server.evaluation.simulator;

import ai.core.server.evaluation.domain.EvalBodies;

import java.util.List;

/**
 * Parsed outcome of a user simulator turn, carrying either the next user message or a
 * conversation termination signal along with all accumulated simulator usage records.
 *
 * @author stephen
 */
public record SimulatorDecision(Kind kind, String message, String reason, List<EvalBodies.SimulatorUsage> usages) {
    public static SimulatorDecision goalReached(String reason) {
        return new SimulatorDecision(Kind.GOAL_REACHED, null, normalizeReason(reason), List.of());
    }

    public static SimulatorDecision abort(String reason) {
        return new SimulatorDecision(Kind.ABORT, null, normalizeReason(reason), List.of());
    }

    public static SimulatorDecision nextMessage(String message) {
        return new SimulatorDecision(Kind.MESSAGE, message, null, List.of());
    }

    private static String normalizeReason(String reason) {
        if (reason == null) return null;
        var trimmed = reason.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public SimulatorDecision withUsages(List<EvalBodies.SimulatorUsage> accumulatedUsages) {
        return new SimulatorDecision(kind, message, reason,
            accumulatedUsages == null ? List.of() : List.copyOf(accumulatedUsages));
    }

    public boolean isGoalReached() {
        return kind == Kind.GOAL_REACHED;
    }

    public boolean isAbort() {
        return kind == Kind.ABORT;
    }

    public enum Kind {
        MESSAGE, GOAL_REACHED, ABORT
    }
}
