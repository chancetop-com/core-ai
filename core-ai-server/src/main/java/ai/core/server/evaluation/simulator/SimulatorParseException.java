package ai.core.server.evaluation.simulator;

/**
 * Thrown when the user simulator produces an empty or ambiguous response.
 *
 * @author stephen
 */
public class SimulatorParseException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public SimulatorParseException(String message) {
        super(message);
    }
}
