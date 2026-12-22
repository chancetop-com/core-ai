package ai.core.agent.guard;

import java.util.Objects;

/**
 * @author Lim Chen
 */
public record ToolEvidenceRecord(int turnIndex, String toolCallId, String toolName, String argsSummary, String rawResult, boolean failed) {
    public ToolEvidenceRecord {
        Objects.requireNonNull(toolName);
    }
}
