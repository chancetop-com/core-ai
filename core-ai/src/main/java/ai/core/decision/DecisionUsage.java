package ai.core.decision;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Token usage reported by a decision provider, optionally broken down by input modality.
 *
 * @author stephen
 */
public record DecisionUsage(int inputTokens, int outputTokens, Map<String, Integer> inputTokensByModality) {
    public DecisionUsage {
        inputTokensByModality = inputTokensByModality == null || inputTokensByModality.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(inputTokensByModality));
    }

    public DecisionUsage(int inputTokens, int outputTokens) {
        this(inputTokens, outputTokens, Map.of());
    }
}
