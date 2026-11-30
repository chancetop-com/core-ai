package ai.core.server.memory.experiment;

/**
 * Attribution for a single injected memory — records whether and how
 * the memory contributed to the outcome.
 *
 * Embedded inside {@link AgentMemoryExperimentRun}, not a standalone collection.
 *
 * @author stephen
 */
public class MemoryAttribution {
    public String memoryId;

    public MemoryLayer memoryLayer;

    public String memoryType;

    public Integer rank;

    public Double score;

    public Boolean selected;

    /** Whether the model actually referenced/utilized this memory (LLM judge or heuristic). */
    public Boolean used;

    /** Whether this memory contributed positively to the outcome. */
    public Boolean helpful;
}
