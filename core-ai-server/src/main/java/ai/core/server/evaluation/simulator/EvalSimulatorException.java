package ai.core.server.evaluation.simulator;

import ai.core.server.evaluation.domain.EvalBodies;

import java.util.List;

/**
 * Thrown when the user simulator fails due to self-looping or exhausted retries.
 * Always carries accumulated token usage so billing remains accurate.
 *
 * @author stephen
 */
public class EvalSimulatorException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public final String reasonCode;
    private final transient List<EvalBodies.SimulatorUsage> accumulatedUsages;

    public EvalSimulatorException(String reasonCode, String message, List<EvalBodies.SimulatorUsage> accumulatedUsages) {
        super(message);
        this.reasonCode = reasonCode;
        this.accumulatedUsages = accumulatedUsages == null ? List.of() : List.copyOf(accumulatedUsages);
    }

    public EvalSimulatorException(String reasonCode, String message, List<EvalBodies.SimulatorUsage> accumulatedUsages,
                                  Throwable cause) {
        super(message, cause);
        this.reasonCode = reasonCode;
        this.accumulatedUsages = accumulatedUsages == null ? List.of() : List.copyOf(accumulatedUsages);
    }

    public List<EvalBodies.SimulatorUsage> accumulatedUsages() {
        return accumulatedUsages;
    }
}
