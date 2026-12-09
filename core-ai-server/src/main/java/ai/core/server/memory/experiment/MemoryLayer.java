package ai.core.server.memory.experiment;

/**
 * Three-tier memory layer.
 *
 * @author stephen
 */
public enum MemoryLayer {
    KNOWLEDGE,
    METHODS,
    TRAJECTORIES;

    public String storedValue() {
        return switch (this) {
            case KNOWLEDGE -> "knowledge";
            case METHODS -> "methods";
            case TRAJECTORIES -> "trajectories";
        };
    }
}
