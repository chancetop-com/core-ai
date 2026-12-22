package ai.core.api.server.run;

import core.framework.api.json.Property;

/**
 * @author Lim Chen
 */
public enum OutcomeGuardStatusView {
    @Property(name = "SATISFIED")
    SATISFIED,
    @Property(name = "NEEDS_REVISION")
    NEEDS_REVISION,
    @Property(name = "MAX_ITERATIONS_REACHED")
    MAX_ITERATIONS_REACHED,
    @Property(name = "GRADER_ERROR")
    GRADER_ERROR
}
