package ai.core.agent.guard;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * @author Lim Chen
 */
public record GradingResult(GuardStatus status, Boolean schemaValid, boolean evidenceTruncated,
                            Map<String, Double> probeScores, List<String> failedCriteria, String feedbackMessage,
                            GraderMode graderMode, boolean graderDegraded, boolean llmFallbackTriggered, String errorMessage) {
    public GradingResult {
        Objects.requireNonNull(status);
        probeScores = probeScores == null ? Map.of() : Map.copyOf(probeScores);
        failedCriteria = failedCriteria == null ? List.of() : List.copyOf(failedCriteria);
    }
}
