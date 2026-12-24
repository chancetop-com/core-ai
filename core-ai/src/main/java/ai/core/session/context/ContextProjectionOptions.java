package ai.core.session.context;

/**
 * @author xander
 */
public record ContextProjectionOptions(Long cutoffLlmSeq, boolean stripSystem, boolean foldToolHistory) {
    public static ContextProjectionOptions forResume() {
        return new ContextProjectionOptions(null, true, false);
    }

    public static ContextProjectionOptions forFork(Long cutoffLlmSeq, boolean foldToolHistory) {
        return new ContextProjectionOptions(cutoffLlmSeq, true, foldToolHistory);
    }
}
