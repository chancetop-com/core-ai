package ai.core.agent.guard;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * @author Lim Chen
 */
public record OutcomeGuardResult(GuardStatus status, Boolean schemaValid, boolean nativeResponseFormatDegraded,
                                 boolean evidenceTruncated, int iterationsUsed, GraderMode graderMode,
                                 Map<String, Double> probeScores, List<String> failedCriteria,
                                 boolean graderDegraded, String errorMessage) {
    public OutcomeGuardResult {
        Objects.requireNonNull(status);
        probeScores = probeScores == null ? Map.of() : Map.copyOf(probeScores);
        failedCriteria = failedCriteria == null ? List.of() : List.copyOf(failedCriteria);
    }
}
