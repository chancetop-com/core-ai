package ai.core.agent.guard;

import java.util.List;
import java.util.Set;

/**
 * @author Lim Chen
 */
public record GraderEnvelopeConfig(int toolEvidenceMaxChars, List<String> evidenceIncludeTools, List<String> evidenceExcludeTools) {
    private static final Set<String> META_TOOLS = Set.of("use_skill", "read_skill_resource", "decide", "write_todos");

    public static GraderEnvelopeConfig defaults() {
        return new GraderEnvelopeConfig(16_000, List.of(), List.of());
    }

    public GraderEnvelopeConfig {
        if (toolEvidenceMaxChars <= 0) throw new IllegalArgumentException("toolEvidenceMaxChars must be positive");
        evidenceIncludeTools = evidenceIncludeTools == null ? List.of() : List.copyOf(evidenceIncludeTools);
        evidenceExcludeTools = evidenceExcludeTools == null ? List.of() : List.copyOf(evidenceExcludeTools);
    }

    boolean includes(String tool) {
        if (evidenceExcludeTools.contains(tool)) return false;
        return evidenceIncludeTools.isEmpty() ? !META_TOOLS.contains(tool) : evidenceIncludeTools.contains(tool);
    }
}
