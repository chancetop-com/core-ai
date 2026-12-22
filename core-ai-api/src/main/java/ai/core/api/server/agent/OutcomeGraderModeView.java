package ai.core.api.server.agent;

import core.framework.api.json.Property;

/**
 * @author Lim Chen
 */
public enum OutcomeGraderModeView {
    @Property(name = "DECISION_WITH_LLM_FALLBACK")
    DECISION_WITH_LLM_FALLBACK,
    @Property(name = "LLM_ONLY")
    LLM_ONLY,
    @Property(name = "DECISION_ONLY")
    DECISION_ONLY
}
