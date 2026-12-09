package ai.core.decision;

import java.util.List;

/**
 * One decision model available to a tool description or a hub client, including supported input modalities.
 *
 * @author stephen
 */
public record DecisionModelHint(String modelId, String displayName, String providerName,
                                String upstreamModel, List<String> inputModalities) {
    public DecisionModelHint {
        inputModalities = inputModalities == null || inputModalities.isEmpty()
                ? List.of("text")
                : List.copyOf(inputModalities);
    }

    public DecisionModelHint(String modelId, String displayName, String providerName, String upstreamModel) {
        this(modelId, displayName, providerName, upstreamModel, List.of("text"));
    }
}
