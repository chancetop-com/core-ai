package ai.core.server.evaluation.grading;

import java.io.Serial;

/**
 * Signals invalid or missing runtime input or reference data required by a grader.
 *
 * @author stephen
 */
public class GraderInputException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public GraderInputException(String message) {
        super(message);
    }

    public GraderInputException(String message, Throwable cause) {
        super(message, cause);
    }
}
