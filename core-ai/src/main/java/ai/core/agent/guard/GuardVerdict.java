package ai.core.agent.guard;

import java.util.Map;
import java.util.Objects;

/**
 * @author Lim Chen
 */
public record GuardVerdict(GuardStatus status, String feedbackMessage, Map<String, String> metadata) {
    public GuardVerdict {
        Objects.requireNonNull(status);
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    public static GuardVerdict satisfied() {
        return new GuardVerdict(GuardStatus.SATISFIED, null, Map.of());
    }

    public static GuardVerdict needsRevision(String feedbackMessage) {
        return new GuardVerdict(GuardStatus.NEEDS_REVISION, feedbackMessage, Map.of());
    }

    public String normalizedOutput() {
        return metadata.get("normalized_output");
    }
}
