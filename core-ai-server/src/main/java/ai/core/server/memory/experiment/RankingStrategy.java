package ai.core.server.memory.experiment;

/**
 * Memory ranking strategy for injection.
 *
 * @author stephen
 */
public enum RankingStrategy {
    SEMANTIC,     // embedding-based semantic search
    BM25,         // keyword-based retrieval
    RECENCY,      // most recently used first
    IMPORTANCE,   // per-memory importance score
    HYBRID,       // combines semantic + recency + importance
    RANDOM;       // random sampling (control group)

    public static RankingStrategy fromValue(String value) {
        for (var s : values()) {
            if (s.name().equalsIgnoreCase(value)) return s;
        }
        return SEMANTIC;
    }
}
