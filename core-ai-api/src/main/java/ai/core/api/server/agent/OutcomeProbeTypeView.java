package ai.core.api.server.agent;

import core.framework.api.json.Property;

/**
 * @author Lim Chen
 */
public enum OutcomeProbeTypeView {
    @Property(name = "noul")
    NOUL,
    @Property(name = "choice")
    CHOICE,
    @Property(name = "score")
    SCORE
}
